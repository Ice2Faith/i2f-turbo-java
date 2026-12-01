package i2f.lru;

import i2f.clock.SystemClock;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 自适应 LRU 缓存：HashMap 索引 + 双向链表维护访问序，全部读写由一把 {@link ReentrantLock} 保护。
 * <p>
 * 命中固定做三件事：
 * <ol>
 *     <li>惰性衰减：距上次衰减满 {@link #DECAY_TIME_MS} 就按窗口数扣减频率，最低保留 1，
 *     避免长期未访问的节点靠历史高频长期占位；</li>
 *     <li>概率递增：按 Redis LFU 的方式 {@code 1 / ((frequency - LFU_INIT_VAL) * LFU_LOG_FACTOR + 1)}
 *     递增频率(上限 {@link #MAX_FREQUENCY})，频率越高越难继续增长；</li>
 *     <li>回到头部：命中即把节点移到链表头部(最近使用端)，热数据始终处于最安全的位置。</li>
 * </ol>
 * <p>
 * 淘汰：从链表尾部跳过最近插入的若干个节点后，再采样 {@link #EVICT_SAMPLE} 个节点，
 * 淘汰有效频率(扣除惰性衰减)最低的一个；频率相同时优先淘汰更靠尾部的节点，
 * 因此 LRU 顺序仍是次级依据，而一次性大批量访问无法把热数据挤出。
 * <p>
 * 跳过最近插入的节点，是给新数据留出一次"被再次命中"的窗口：否则 ABAB 这类交替回访会因为
 * 新节点频率最低而互相淘汰，双方永远无法晋升。
 * <p>
 * 可观测性：{@link #hitRate()}、{@link #evictionCount()}、{@link #avgEvictedFrequency()}
 * 给出命中率与淘汰质量，用于判断容量是否匹配工作集。
 * <p>
 * 写入：新 key 插入链表尾端(probation 段)，是"尚未验证"数据的落脚点；只有再次被命中晋升到头部后
 * 才真正进入热点区。一次性冷数据写入后若不再被访问，撑过最近几次淘汰就会进入采样范围并被优先清理。
 * <p>
 * null 语义：值为 null 等同于未命中，get 返回 null，getOrElse/putIfAbsent/putAll 不会写入 null，
 * 因此本缓存不适合缓存 null 值(put 不拦截 null，但该值将读不出来)。
 */
public class AdaptiveLruCache<K, V> implements Map<K, V> {

    /**
     * 淘汰采样个数：从链表尾部向前取这么多个节点，淘汰其中有效频率最低的一个
     * <p>
     * 调大：采样更充分，更能选中真正最冷的节点，抗污染更强，代价是每次淘汰多做几次频率折算；
     * 调小：淘汰更快，但尾部混有少量热数据时容易误杀，抗污染能力下降。
     * <p>
     * 它同时决定了 {@link #PROBATION_SKIP} 的上限：跳过数不得超过 {@code EVICT_SAMPLE - 1}。
     */
    private static final int EVICT_SAMPLE = 3;

    /**
     * 淘汰时跳过的最近插入节点数，实际生效值由 {@link #resolveProbationSkip(int)} 收窄
     * <p>
     * 新节点插入后频率恒为 {@link #LFU_INIT_VAL}，是缓存中的最低值，一旦立即参与采样必然被选中。
     * 于是 {@code A B A B} 这类两组 key 交替回访的负载会互相淘汰，双方永远拿不到第二次命中机会，命中率恒为 0。
     * 跳过最近插入的节点后，新节点要等后续若干次写入才会进入采样范围，中间那次访问足以让它命中并
     * {@code moveToHead} 晋升，从而稳住。
     * <p>
     * 值的影响(设值为 n)：
     * <ul>
     *     <li>n = 0：退化为纯采样淘汰，{@code ABAB} 与 {@code ABCABC} 交替访问的稳态命中率都是 0%；</li>
     *     <li>n = 1：能稳住两组 key 的交替({@code ABAB})，三组交替仍为 0%；</li>
     *     <li>n = 2：能稳住三组 key 的交替，代价是尾部固定保留 3 个槽位；</li>
     *     <li>n 越大：能稳住的交替组数越多(需 n ≥ 组数 - 1)，尾部被"尚未验证"数据占用的槽位也越多(固定 n + 1 个)。</li>
     * </ul>
     * 值不得超过 {@link #EVICT_SAMPLE} - 1，否则采样范围不再覆盖最老节点，
     * "同频时淘汰最久未访问者"这层次级判据会失效。
     */
    private static final int PROBATION_SKIP = 2;

    /**
     * 新节点的初始频率，同时也是"确定性递增"的门槛
     * <p>
     * 频率不高于该值时 {@link #logIncr(int)} 直接 +1 不做概率判断，因此新节点第一次命中必定升到 6。
     * <p>
     * 调大：新数据需要更多次命中才能与老数据拉开差距，冷启动阶段抗污染更强，
     * 但真正持续访问的新热点也要更久才能爬到安全区；
     * 调小：升温更快，热数据能更快得到保护，但一次性冷数据也更容易在少数几次命中后就"假装"成热数据。
     */
    public static final int LFU_INIT_VAL = 5;
    /**
     * 频率增长的对数因子，控制"越热越难继续升温"的斜率
     * <p>
     * 递增概率为 {@code 1 / ((frequency - LFU_INIT_VAL) * LFU_LOG_FACTOR + 1)}。
     * <p>
     * 调大：增长更慢更平缓，区分度集中在低频段，长期热点不会迅速顶到上限；
     * 调小：增长更快，短期爆发的高频访问能迅速获得保护，但也更容易被突发流量刷高。
     */
    public static final double LFU_LOG_FACTOR = 10;
    /**
     * 惰性衰减的时间窗口：距上次衰减满这么久，就按窗口数扣减频率，最低保留 1
     * <p>
     * 取 2 秒而非 Redis 默认的 1 分钟，是因为后者按"每秒几万次访问"的吞吐设计，
     * 而本实现单线程可达千万次/秒，1 分钟的窗口会让秒级突发的污染痕迹滞留过久。
     * <p>
     * 调大：历史热度保留更久，长期热点更稳定，但一次性流量造成的高频会滞留更长时间；
     * 调小：热度回落更快，抗突发污染更强，但稳定的热数据也会频繁掉回低位，
     * 需要在衰减后重新升温，淘汰时更容易被误杀。
     */
    public static final long DECAY_TIME_MS = 2000;
    /**
     * 频率上限
     * <p>
     * 达到上限后不再递增，此时所有顶到上限的节点在淘汰比较中完全等价。
     * 调大：高频段仍能区分，但每级增长的概率极低，实际收益有限；
     * 调小：更快进入"同频"状态，区分度下降。255 与 Redis 的 {@code LFU_MAX_FREQUENCY} 一致。
     */
    public static final int MAX_FREQUENCY = 255;

    private int capacity;                      // 容量上限
    private int probationSkip;                 // 实际生效的跳过数：PROBATION_SKIP 与容量约束取小
    private final Map<K, Node<K, V>> cacheMap; // 键 -> 链表节点索引
    private final Node<K, V> head;             // 虚拟头节点(最近使用端)
    private final Node<K, V> tail;             // 虚拟尾节点(淘汰端)

    /**
     * 读写共用的一把互斥锁：临界区都只有几步指针操作，用单锁即可
     */
    private final ReentrantLock lock = new ReentrantLock();

    // 运行统计：只在锁内自增，读取时也持同一把锁，因此不需要 volatile
    private long hits;                  // 命中次数
    private long misses;                // 未命中次数
    private long evictions;             // 淘汰次数
    private long evictedFrequencySum;   // 每次淘汰时的有效频率之和，用于计算淘汰质量

    /**
     * 默认构造器
     *
     * @param capacity 缓存容量上限
     * @throws IllegalArgumentException capacity 非正数时抛出
     */
    public AdaptiveLruCache(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must gather than 0");
        }
        this.capacity = capacity;
        this.probationSkip = resolveProbationSkip(capacity);
        this.cacheMap = new HashMap<>(capacity);
        this.head = new Node<>(null, null);
        this.tail = new Node<>(null, null);
        head.next = tail;
        tail.prev = head;
    }

    /**
     * 语义化别名，等价于 {@code new AdaptiveLruCache<>(capacity)}
     */
    public static <K, V> AdaptiveLruCache<K, V> lru(int capacity) {
        return new AdaptiveLruCache<>(capacity);
    }

    /**
     * 获取缓存值：命中则递增频率并把节点移到链表头部
     *
     * @param key 缓存键
     * @return 缓存值；键不存在或对应值为 null 时返回 null
     */
    @Override
    public V get(Object key) {
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node == null) {
                misses++;
                return null;
            }
            hits++;
            touch(node);
            return node.value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 获取值，获取不到则调用supplier进行获取值，并进行put保存
     * <p>
     * 注意：supplier 不持有任何锁执行，避免慢加载(IO/DB)阻塞其它读写线程；
     * 并发下同一 key 可能被重复加载，写入前会再确认一次，尽量复用已加载的值。
     *
     * @param key      缓存键
     * @param supplier 加载器，入参为 key，返回需要缓存的值；返回 null 表示不缓存
     * @return 缓存值或加载值，加载结果为 null 时返回 null
     */
    public V getOrElse(K key, Function<K, V> supplier) {
        Objects.requireNonNull(supplier);

        // 1. 先走正常读取流程(命中时按 get 的策略更新频率与位置)
        V value = get(key);
        if (value != null) {
            return value;
        }

        // 2. 未命中，锁外执行加载
        V loaded = supplier.apply(key);
        if (loaded == null) {
            // 不缓存 null，避免空值污染缓存，也避免 get 与未命中语义混淆
            return null;
        }

        // 3. 并发场景下可能已被其它线程写入，先确认再写入，减少无谓覆盖
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node != null && node.value != null) {
                return node.value;
            }

            // 锁可重入，直接复用 put 的插入、频率初始化与容量淘汰逻辑
            put(key, loaded);
        } finally {
            lock.unlock();
        }

        return loaded;
    }

    /**
     * 命中后的频率与位置更新，调用方必须已持有锁
     * <p>
     * 处理顺序：惰性衰减 -> 概率递增频率 -> 回到链表头部。
     *
     * @param node 命中的节点
     */
    private void touch(Node<K, V> node) {
        long now = SystemClock.currentTimeMillis();
        long diff = now - node.lastDecayTime;
        if (diff > DECAY_TIME_MS) {
            // 惰性衰减：每满一个衰减窗口扣 1，最低保留 1。只在真正衰减时刷新基准时间，
            // 这样频率会随时间持续回落，而不是每次命中都从头计时
            node.frequency = (int) Math.max(1, node.frequency - diff / DECAY_TIME_MS);
            node.lastDecayTime = now;
        }

        node.frequency = logIncr(node.frequency);

        if (node.prev != head) {
            moveToHead(node);
        }
    }

    /**
     * 写入缓存
     * <p>
     * 键已存在：覆盖值，随后递增频率并移到链表头部；
     * 键不存在：容量已满时先按 {@link #removeOldest()} 的采样规则淘汰一个节点，再以 {@link #LFU_INIT_VAL}
     * 为初始频率插入链表尾端(probation 段)，命中后才晋升到头部。
     * <p>
     * 注意：本方法不拦截 null 值，但写入的 null 在 get 中与未命中不可区分，不建议这样用。
     *
     * @param key   缓存键
     * @param value 缓存值
     * @return 旧值；键不存在时返回 null
     */
    @Override
    public V put(K key, V value) {
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node != null) {
                V old = node.value;
                node.value = value;
                touch(node);
                return old;
            }

            if (cacheMap.size() >= capacity) {
                removeOldest();
            }

            Node<K, V> newNode = new Node<>(key, value);
            newNode.frequency = LFU_INIT_VAL;
            cacheMap.put(key, newNode);
            addToProbation(newNode);
            return null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 淘汰一个节点并同步索引，调用方必须已持有锁且链表至少含一个真实节点
     * <p>
     * 从尾端向前跳过最近插入的若干个节点(见 {@link #probationSkip})后，再采样 {@link #EVICT_SAMPLE} 个节点，
     * 淘汰有效频率最低者；频率相同时保留更靠尾部的节点作为淘汰对象，使 LRU 顺序成为次级依据，
     * 一次性大批量访问因此无法把热数据全部挤出。
     * <p>
     * 采样用严格小于比较，频率相同的候选不会顶替采样起点，
     * 因此尾部整体同频时淘汰对象自然退回最久未访问的那一个。
     * <p>
     * 跳过最近插入的节点是为了给新节点一次被命中的机会(见 {@link #PROBATION_SKIP})；
     * 节点不足(容量很小)时跳过会被安全退化，至少保留 {@code tail.prev} 作为唯一候选。
     */
    private void removeOldest() {
        long now = SystemClock.currentTimeMillis();

        Node<K, V> start = tail.prev;
        for (int skipped = 0; skipped < probationSkip && start.prev != head; skipped++) {
            start = start.prev;
        }

        Node<K, V> victim = start;
        int victimFreq = effectiveFrequency(victim, now);
        Node<K, V> candidate = victim;
        for (int i = 1; i < EVICT_SAMPLE && candidate.prev != head; i++) {
            candidate = candidate.prev;
            int freq = effectiveFrequency(candidate, now);
            if (freq < victimFreq) {
                victim = candidate;
                victimFreq = freq;
            }
        }
        removeNode(victim);
        cacheMap.remove(victim.key);
        evictions++;
        evictedFrequencySum += victimFreq;
    }

    /**
     * 有效频率：把惰性衰减折算进当前频率，供淘汰时比较热度
     * <p>
     * 折算规则与 touch 一致(每满一个 {@link #DECAY_TIME_MS} 扣 1，最低保留 1)，
     * 避免长期未访问的节点靠历史高频长期占位。调用方必须已持有锁。
     *
     * @param node 待评估节点
     * @param now  本次淘汰统一的当前时间，避免逐个候选重复取时钟
     * @return 折算衰减后的频率
     */
    private int effectiveFrequency(Node<K, V> node, long now) {
        long diff = now - node.lastDecayTime;
        if (diff <= DECAY_TIME_MS) {
            return node.frequency;
        }
        return (int) Math.max(1, node.frequency - diff / DECAY_TIME_MS);
    }

    // ---------- 运行统计 ----------

    /**
     * 命中次数：节点存在即计为命中(即使其值为 null)
     */
    public long hitCount() {
        lock.lock();
        try {
            return hits;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 未命中次数
     */
    public long missCount() {
        lock.lock();
        try {
            return misses;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 淘汰次数
     */
    public long evictionCount() {
        lock.lock();
        try {
            return evictions;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 命中率
     *
     * @return hits / (hits + misses)，尚未发生读写时返回 0
     */
    public double hitRate() {
        lock.lock();
        try {
            long total = hits + misses;
            return total == 0 ? 0 : (double) hits / total;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 淘汰时的平均有效频率
     * <p>
     * 持续走高说明缓存相对工作集偏小(一直在淘汰有价值的数据)；稳定在 {@link #LFU_INIT_VAL}
     * 附近说明淘汰的确实都是一次性数据。
     *
     * @return 平均频率，尚未发生淘汰时返回 0
     */
    public double avgEvictedFrequency() {
        lock.lock();
        try {
            return evictions == 0 ? 0 : (double) evictedFrequencySum / evictions;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 计算实际生效的跳过数
     * <p>
     * 两道限制：不超过容量的 1/8(小缓存尾部每个槽位都很宝贵，不做额外保留)；
     * 且不超过 {@code EVICT_SAMPLE - 1}(否则采样窗口不再覆盖最老节点，同频时淘汰对象的 LRU 次级依据失效)。
     *
     * @param capacity 当前容量上限
     * @return 实际生效的跳过数
     */
    private static int resolveProbationSkip(int capacity) {
        return Math.min(PROBATION_SKIP, Math.min(EVICT_SAMPLE - 1, capacity / 8));
    }

    /**
     * 调整容量上限
     * <p>
     * 收缩时从尾部按淘汰规则依次清理，直到数量不超过新上限；容量变化会同步重算实际生效的跳过数。
     *
     * @param capacity 新的容量上限
     * @throws IllegalArgumentException capacity 非正数时抛出
     */
    public void setCapacity(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must gather than 0");
        }
        lock.lock();
        try {
            while (cacheMap.size() > capacity) {
                removeOldest();
            }
            this.capacity = capacity;
            this.probationSkip = resolveProbationSkip(capacity);
        } finally {
            lock.unlock();
        }
    }

    public <R> R atomic(Function<AdaptiveLruCache<K, V>, R> consumer) {
        lock.lock();
        try {
            return consumer.apply(this);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 如果不存在值的时候插入 (原子判断并写入)
     * <p>
     * “已存在”的判定与 get(key) 保持一致：节点不存在或节点值为 null 均视为不存在，
     * 因此值为 null 时不写入(本实现的 null 等同于未命中)。
     *
     * @param key   缓存键
     * @param value 待缓存值，为 null 时直接忽略
     */
    @Override
    public V putIfAbsent(K key, V value) {
        V ret = null;

        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node != null && node.value != null) {
                // 已存在有效值，保持原值与原访问序不变
                ret = node.value;
                return ret;
            }
            // 锁可重入，直接复用 put 的插入、频率初始化与容量淘汰逻辑
            put(key, value);
        } finally {
            lock.unlock();
        }

        return ret;
    }

    /**
     * 批量写入缓存 (整批原子写入)
     * <p>
     * 值为 null 的条目会被忽略(本实现的 null 等同于未命中)；
     * 写入过程中超出容量的旧数据由 put 的淘汰策略逐步挤出。
     *
     * @param map 待写入的键值对，为 null 或空时不执行任何操作
     */
    @Override
    public void putAll(Map<? extends K, ? extends V> map) {
        if (map == null || map.isEmpty()) {
            return;
        }

        lock.lock();
        try {
            for (Entry<? extends K, ? extends V> entry : map.entrySet()) {
                // 锁可重入，直接复用 put 的频率初始化与容量淘汰逻辑
                put(entry.getKey(), entry.getValue());
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * 返回所有键的副本
     * <p>
     * 顺序与链表一致：最近访问的在前、最久未访问的在后；刚写入的 key 排在最后(probation 段)，
     * 命中后才晋升到前面。副本可自由修改，不影响缓存。
     *
     * @return 键集合副本
     */
    @Override
    public Set<K> keySet() {
        lock.lock();
        try {
            Set<K> result = new LinkedHashSet<>(cacheMap.size());
            for (Node<K, V> node = head.next; node != tail; node = node.next) {
                result.add(node.key);
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 返回所有值的副本
     * <p>
     * 顺序与链表一致：最近访问的在前、最久未访问的在后；刚写入的 key 排在最后(probation 段)。
     * 副本可自由修改，不影响缓存。
     *
     * @return 值列表副本；若曾用 put 写入 null，列表中会包含 null
     */
    @Override
    public Collection<V> values() {
        lock.lock();
        try {
            List<V> result = new ArrayList<>(cacheMap.size());
            for (Node<K, V> node = head.next; node != tail; node = node.next) {
                result.add(node.value);
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 直接返回一个副本，使用AbstractMap.SimpleEntry构造元素
     * <p>
     * 顺序与链表一致：最近访问的在前、最久未访问的在后；刚写入的 key 排在最后(probation 段)。
     * SimpleEntry 是副本，修改它不影响缓存。
     *
     * @return 键值对列表，元素为新构造的 AbstractMap.SimpleEntry，其值为缓存中的原始值(可能为 null)
     */
    public List<Entry<K, V>> entries() {
        lock.lock();
        try {
            List<Entry<K, V>> result = new ArrayList<>(cacheMap.size());
            for (Node<K, V> node = head.next; node != tail; node = node.next) {
                result.add(new AbstractMap.SimpleEntry<>(node.key, node.value));
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 直接返回一个Map副本，使用LinkedHashMap存放结果副本
     * <p>
     * 顺序与链表一致：最近访问的在前、最久未访问的在后；刚写入的 key 排在最后(probation 段)。
     * 返回的是副本，修改它不影响缓存。
     *
     * @return LinkedHashMap 结果副本
     */
    public Map<K, V> copyMap() {
        lock.lock();
        try {
            Map<K, V> result = new LinkedHashMap<>(cacheMap.size());
            for (Node<K, V> node = head.next; node != tail; node = node.next) {
                result.put(node.key, node.value);
            }
            return result;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 移除指定 Key
     *
     * @param key 缓存键
     * @return 被移除的值；键不存在时返回 null(与“值本身为 null”不可区分)
     */
    @Override
    public V remove(Object key) {
        lock.lock();
        try {
            Node<K, V> node = cacheMap.remove(key);
            if (node != null) {
                removeNode(node);
                return node.value;
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 检查是否包含某个 Key
     * <p>
     * 仅判断键是否存在，不递增频率、不调整位置；含 null 值的节点同样返回 true(与 get 返回 null 不完全一致)。
     *
     * @param key 缓存键
     * @return 索引中存在该键则返回 true，不考虑对应值是否为 null
     */
    @Override
    public boolean containsKey(Object key) {
        lock.lock();
        try {
            return cacheMap.containsKey(key);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 清空所有缓存
     * <p>
     * 直接清空索引 map，并把链表重置为仅剩 head 与 tail 两个哨兵节点的空链表。
     */
    @Override
    public void clear() {
        lock.lock();
        try {
            cacheMap.clear();
            head.next = tail;
            tail.prev = head;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 判断缓存是否为空
     * <p>
     * 以链表是否只剩哨兵节点判断，正常情况下与 size() == 0 等价。
     *
     * @return 无有效节点时返回 true
     */
    @Override
    public boolean isEmpty() {
        lock.lock();
        try {
            return head.next == tail;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 获取当前缓存的键值对数量
     * <p>
     * 取索引 map 的大小，不会超过构造时指定的 capacity。
     *
     * @return 当前缓存的键值对数量
     */
    @Override
    public int size() {
        lock.lock();
        try {
            return cacheMap.size();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Redis LFU 核心：概率对数递增
     * <p>
     * 达到 {@link #MAX_FREQUENCY} 后不再递增；基数为 {@code frequency - LFU_INIT_VAL}
     * (进入概率分支时该差值必为正)，递增概率为 {@code 1 / (基数 * LFU_LOG_FACTOR + 1)}，
     * 即频率越高越难继续增长；频率不高于 LFU_INIT_VAL(含刚被衰减到 1)时直接 +1，不做概率判断。
     *
     * @param frequency 当前频率(0 ~ {@link #MAX_FREQUENCY})
     * @return 递增后的频率
     */
    private int logIncr(int frequency) {
        if (frequency >= MAX_FREQUENCY) {
            return MAX_FREQUENCY;
        }
        if (frequency <= LFU_INIT_VAL) {
            return frequency + 1;
        }

        double proba = 1.0 / ((frequency - LFU_INIT_VAL) * LFU_LOG_FACTOR + 1);
        return ThreadLocalRandom.current().nextDouble() < proba ? frequency + 1 : frequency;
    }

    // --- 双向链表基础操作 (内部方法，不加锁，调用方必须已持有锁) ---

    /**
     * 把节点插入到链表头部(最近使用端)，节点不得已在链表中
     */
    private void addToHead(Node<K, V> node) {
        node.prev = head;
        node.next = head.next;
        head.next.prev = node;
        head.next = node;
    }

    /**
     * 把节点插入到链表尾端(probation 段)：位于最后一个真实节点之后、哨兵尾节点之前
     * <p>
     * 该位置距离淘汰端最近，是"尚未验证"数据的落脚点。{@link #removeOldest()} 会跳过最近的
     * {@link #probationSkip} 个节点，因此新数据插入后还能撑过若干次淘汰；这期间若被命中，
     * {@code moveToHead} 会把它晋升到头部(热点区)，否则它进入采样范围后会被优先清理，
     * 新数据因此不会长期挤占热数据的位置。
     */
    private void addToProbation(Node<K, V> node) {
        node.next = tail;
        node.prev = tail.prev;
        tail.prev.next = node;
        tail.prev = node;
    }

    /**
     * 把节点从链表上摘下，不清空其 prev/next 指针，也不修改索引 map
     */
    private void removeNode(Node<K, V> node) {
        node.prev.next = node.next;
        node.next.prev = node.prev;
    }

    /**
     * 移动到头部：先摘除再插入头部
     */
    private void moveToHead(Node<K, V> node) {
        removeNode(node);
        addToHead(node);
    }

    /**
     * 内部节点类：既是双向链表节点，也是索引 map 的 value
     */
    private static class Node<K, V> {
        K key;                 // 缓存键(哨兵节点为 null)
        V value;               // 缓存值(哨兵节点为 null)
        int frequency;         // 频率计数：哨兵恒为 0，真实节点 1 ~ MAX_FREQUENCY
        long lastDecayTime;    // 最近一次衰减的时间戳，用作惰性衰减基准
        Node<K, V> prev, next; // 双向链表前后指针

        Node(K key, V value) {
            this.key = key;
            this.value = value;
            // 新节点(含哨兵)以当前时间作为衰减基准
            this.lastDecayTime = SystemClock.currentTimeMillis();
        }
    }

    @Override
    public boolean containsValue(Object value) {
        lock.lock();
        try {
            for (Node<K, V> node = head.next; node != tail; node = node.next) {
                if (Objects.equals(value, node.value)) {
                    return true;
                }
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return new LinkedHashSet<>(entries());
    }

    /**
     * 获取值：命中时与 get 一致(更新频率与位置)，未命中直接返回默认值，不会把默认值写入缓存
     */
    @Override
    public V getOrDefault(Object key, V defaultValue) {
        V value = get(key);
        return value != null ? value : defaultValue;
    }

    @Override
    public void replaceAll(BiFunction<? super K, ? super V, ? extends V> function) {
        Objects.requireNonNull(function);
        lock.lock();
        try {
            cacheMap.replaceAll((k, v) -> {
                v.value = function.apply(k, v.value);
                return v;
            });
        } finally {
            lock.unlock();
        }
    }


    @Override
    public boolean replace(K key, V oldValue, V newValue) {
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node != null && Objects.equals(node.value, oldValue)) {
                node.value = newValue;
                return true;
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public V replace(K key, V value) {
        V ret = null;
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node != null) {
                ret = node.value;
                node.value = value;
            }
        } finally {
            lock.unlock();
        }
        return ret;
    }

    @Override
    public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
        Objects.requireNonNull(mappingFunction);
        return getOrElse(key, k -> mappingFunction.apply(k));
    }

    @Override
    public V computeIfPresent(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
        Objects.requireNonNull(remappingFunction);

        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            if (node == null || node.value == null) {
                return null;
            }

            V newValue = remappingFunction.apply(key, node.value);
            if (newValue == null) {
                remove(key);
                return null;

            }

            put(key, newValue);
            return newValue;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public V compute(K key, BiFunction<? super K, ? super V, ? extends V> remappingFunction) {
        Objects.requireNonNull(remappingFunction);
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            V oldValue = node == null ? null : node.value;

            V newValue = remappingFunction.apply(key, oldValue);
            if (newValue == null) {
                // delete mapping
                if (node != null) {
                    // something to remove
                    remove(key);
                    return null;
                } else {
                    // nothing to do. Leave things as they were.
                    return null;
                }
            } else {
                // add or replace old mapping
                put(key, newValue);
                return newValue;
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> remappingFunction) {
        Objects.requireNonNull(remappingFunction);
        Objects.requireNonNull(value);
        lock.lock();
        try {
            Node<K, V> node = cacheMap.get(key);
            V oldValue = node == null ? null : node.value;

            V newValue = (oldValue == null) ? value : remappingFunction.apply(oldValue, value);
            if (newValue == null) {
                remove(key);
            } else {
                put(key, newValue);
            }
            return newValue;
        } finally {
            lock.unlock();
        }
    }
}