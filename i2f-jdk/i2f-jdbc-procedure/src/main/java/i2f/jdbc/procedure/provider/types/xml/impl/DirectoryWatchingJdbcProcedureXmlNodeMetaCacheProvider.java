package i2f.jdbc.procedure.provider.types.xml.impl;

import i2f.jdbc.procedure.consts.AttrConsts;
import i2f.jdbc.procedure.consts.XProc4jConsts;
import i2f.jdbc.procedure.event.XProc4jEventHandler;
import i2f.jdbc.procedure.event.impl.DefaultXProc4jEventHandler;
import i2f.jdbc.procedure.log.JdbcProcedureLogger;
import i2f.jdbc.procedure.log.impl.DefaultJdbcProcedureLogger;
import i2f.jdbc.procedure.parser.JdbcProcedureParser;
import i2f.jdbc.procedure.parser.data.XmlNode;
import i2f.jdbc.procedure.provider.event.ProcedureMetaProviderChangeEvent;
import i2f.resources.ResourceUtil;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * @author Ice2Faith
 * @date 2025/4/16 13:57
 */
@Data
@NoArgsConstructor
public class DirectoryWatchingJdbcProcedureXmlNodeMetaCacheProvider extends AbstractJdbcProcedureXmlNodeMetaCacheProvider implements Runnable {
    protected final CopyOnWriteArraySet<File> dirs = new CopyOnWriteArraySet<>();
    protected final AtomicBoolean enableScanWhenWatching = new AtomicBoolean(true);
    protected final ConcurrentHashMap<String, XmlNode> nodeMap = new ConcurrentHashMap<>();
    // 已成功注册监听的目录及其对应的 WatchKey
    protected final ConcurrentHashMap<Path, WatchKey> watchKeys = new ConcurrentHashMap<>();
    // 排队等待异步解析的文件，用于合并同一文件的重复事件
    protected final ConcurrentHashMap<String, AtomicBoolean> pendingHandles = new ConcurrentHashMap<>();
    protected volatile WatchService watcher;
    protected volatile XProc4jEventHandler eventHandler = new DefaultXProc4jEventHandler();
    protected volatile Thread loopThread = null;
    protected volatile JdbcProcedureLogger logger = new DefaultJdbcProcedureLogger();
    protected ExecutorService parsePool = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "jdbc-proc-watcher-parser");
        thread.setDaemon(true);
        return thread;
    });

    public DirectoryWatchingJdbcProcedureXmlNodeMetaCacheProvider(List<String> locations) {
        if (locations == null) {
            return;
        }
        Set<File> paths = ResourceUtil.getResourcesFiles(locations);
        this.dirs.addAll(paths);
    }

    public DirectoryWatchingJdbcProcedureXmlNodeMetaCacheProvider(CopyOnWriteArraySet<File> dirs) {
        if (dirs == null) {
            return;
        }
        this.dirs.addAll(dirs);
    }

    public static void main(String[] args) {
        Set<File> paths = ResourceUtil.getResourcesFiles(Arrays.asList("classpath*:procedure/", "resources", "classpath:com", "file:/E:/procedure"));
        CopyOnWriteArraySet<File> dirs = new CopyOnWriteArraySet<>(paths);

//        File file=new File("./src/main/resources/procedure");
//        CopyOnWriteArraySet<File> dirs=new CopyOnWriteArraySet<>();
//        dirs.add(file);

        DirectoryWatchingJdbcProcedureXmlNodeMetaCacheProvider provider = new DirectoryWatchingJdbcProcedureXmlNodeMetaCacheProvider(dirs);
        provider.watching();
        provider.loopHandleEvents();
        System.out.println("ok");
    }

    public static void walkFileTree(File file, Predicate<File> consumer) {
        if (file == null) {
            return;
        }
        if (!consumer.test(file)) {
            return;
        }
        try {
            File[] files = file.listFiles();
            if (files == null) {
                return;
            }
            for (File item : files) {
                try {
                    walkFileTree(item, consumer);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void notifyChange(Map<String, XmlNode> nodeMap) {
        ProcedureMetaProviderChangeEvent event = new ProcedureMetaProviderChangeEvent();
        event.setProvider(this);
        if (nodeMap == null) {
            nodeMap = new LinkedHashMap<>(this.nodeMap);
        }
        event.setMetaMap(parseMetaMap(nodeMap));
        if (eventHandler != null) {
            eventHandler.publish(event);
        }
    }

    public synchronized void watching() {
        try {
            if (watcher == null) {
                watcher = FileSystems.getDefault().newWatchService();
            }
            for (File dir : dirs) {
                if (dir == null) {
                    continue;
                }
                if (!dir.exists()) {
                    continue;
                }
                registerAll(Paths.get(dir.getAbsolutePath()));
                if (enableScanWhenWatching.get()) {
                    walkFileTree(dir, (file) -> {
                        handleXmlNodeFile(file, false);
                        return true;
                    });
                }
            }
            if (!nodeMap.isEmpty()) {
                notifyChange(nodeMap);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    // 注册目录及其子目录
    protected void registerAll(Path start) throws IOException {
        if (start == null || !Files.isDirectory(start)) {
            return;
        }
        Files.walkFileTree(start, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                try {
                    register(dir);
                } catch (Exception e) {
                    // 目录可能在遍历过程中被删除，忽略单个目录的注册失败
                    e.printStackTrace();
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }


    protected synchronized void register(Path dir) throws IOException {
        Path path = dir.toAbsolutePath().normalize();
        WatchKey existKey = watchKeys.get(path);
        if (existKey != null) {
            if (existKey.isValid()) {
                return;
            }
            // 目录被删除后重新创建时，旧的 key 已失效，需要重新注册
            existKey.cancel();
            watchKeys.remove(path, existKey);
        }

        WatchKey key = path.register(watcher,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_DELETE,
                StandardWatchEventKinds.ENTRY_MODIFY);
        watchKeys.put(path, key);

        logger.logDebug(XProc4jConsts.NAME + " watching directory: " + path);

    }

    @Override
    public void run() {
        synchronized (this) {
            if (this.watcher == null) {
                this.watching();
            }
        }
        this.loopHandleEvents();
    }

    public synchronized void runOnBackground() {
        if (loopThread != null) {
            return;
        }
        loopThread = new Thread(this);
        loopThread.setDaemon(true);
        loopThread.setName("jdbc-proc-watcher");
        loopThread.start();
    }

    // 处理所有事件
    void loopHandleEvents() {
        synchronized (this) {
            if (this.watcher == null) {
                this.watching();
            }
        }
        while (true) {
            WatchKey key;
            try {
                key = watcher.take();
            } catch (InterruptedException x) {
                return;
            } catch (ClosedWatchServiceException x) {
                return;
            }

            Path parent = null;
            Watchable watchable = key.watchable();
            if (watchable instanceof Path) {
                parent = (Path) watchable;
            }

            for (WatchEvent<?> event : key.pollEvents()) {
                WatchEvent.Kind<?> kind = event.kind();

                // 事件缓冲区溢出，部分事件已丢失，只能全量重新注册并扫描
                if (kind == StandardWatchEventKinds.OVERFLOW) {
                    rescanAll();
                    continue;
                }

                Object context = event.context();
                if (!(context instanceof Path)) {
                    continue;
                }
                if (parent == null) {
                    continue;
                }

                // 注意：同一文件的相同类型事件会被合并（event.count() > 1），
                // 不能因为 count > 1 就直接丢弃，否则新增/修改会被漏掉
                Path fullPath = parent.resolve((Path) context);
                File file = fullPath.toFile();

                if (StandardWatchEventKinds.ENTRY_DELETE == kind) {
                    continue;
                }

                if (Files.isDirectory(fullPath)) {
                    // 新增的目录不会自动被监听，需要重新注册其整棵子树，并扫描其中已有的文件
                    handleNewDirectory(fullPath);
                    continue;
                }

                // 文件变化放到单独的解析线程中处理，避免解析/重试阻塞事件轮询
                submitHandleXmlNodeFile(file);
            }

            boolean valid = key.reset();
            if (!valid) {
                // 目录可能已被删除/重命名，只移除该目录的 key，不能退出循环，否则后续所有目录都不再被监听
                if (parent != null) {
                    watchKeys.remove(parent, key);
                }
            }
        }
    }

    protected void handleNewDirectory(Path dir) {
        try {
            if (!Files.isDirectory(dir)) {
                return;
            }
            // 先注册再扫描，保证扫描期间新产生的文件事件不会丢失
            registerAll(dir);
            walkFileTree(dir.toFile(), (item) -> {
                if (item.isFile()) {
                    submitHandleXmlNodeFile(item);
                }
                return true;
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    protected void rescanAll() {
        for (File dir : dirs) {
            if (dir == null || !dir.exists()) {
                continue;
            }
            try {
                registerAll(dir.toPath().toAbsolutePath().normalize());
            } catch (Exception e) {
                e.printStackTrace();
            }
            walkFileTree(dir, (file) -> {
                if (file.isFile()) {
                    submitHandleXmlNodeFile(file);
                }
                return true;
            });
        }
    }

    protected void submitHandleXmlNodeFile(File file) {
        if (file == null) {
            return;
        }
        final String key = file.getAbsolutePath();
        final AtomicBoolean marker = new AtomicBoolean(false);
        AtomicBoolean exist = pendingHandles.putIfAbsent(key, marker);
        if (exist != null) {
            // 已有排队或处理中的任务，打上标记让其处理完后再解析一次，确保读到最新内容
            exist.set(true);
            return;
        }
        parsePool.submit(() -> {
            try {
                while (true) {
                    marker.set(false);
                    handleXmlNodeFile(file, true);
                    if (!marker.get()) {
                        break;
                    }
                }
            } finally {
                pendingHandles.remove(key, marker);
                // 防止在移除与退出之间的极小窗口内到达的事件被漏掉
                if (marker.get()) {
                    submitHandleXmlNodeFile(file);
                }
            }
        });
    }


    public void handleXmlNodeFile(File file, boolean needNotifyChange) {
        if (file == null) {
            return;
        }
        if (!file.isFile()) {
            return;
        }
        String name = file.getName();
        String suffix = "";
        int idx = name.lastIndexOf(".");
        if (idx >= 0) {
            suffix = name.substring(idx + 1);
        }
        if (!"xml".equalsIgnoreCase(suffix)) {
            return;
        }
        Map<String, XmlNode> ret = new HashMap<>();
        try {
            XmlNode node = null;
            Exception lasEx = null;
            // nio 通知发生的时候，有可能文件还没有落盘完成
            // 如果直接读取可能会出现错误，因此延迟重试几次，确保落盘完成
            for (int i = 0; i < 3; i++) {
                try {
                    node = JdbcProcedureParser.parse(file);
                    break;
                } catch (Exception e) {
                    lasEx = e;
                }
                try {
                    Thread.sleep(300);
                } catch (Exception e) {
                }
            }
            if (node == null) {
                if (lasEx != null) {
                    throw lasEx;
                } else {
                    throw new IllegalStateException("read xml file error: " + file.getName());
                }
            }
            if (needNotifyChange) {
                logger.logInfo(XProc4jConsts.NAME + " watching xml-node file change parsed:" + file.getAbsolutePath());
            }
            String id = node.getTagAttrMap().get(AttrConsts.ID);
            if (id != null) {
                ret.put(id, node);
                if (needNotifyChange) {
                    logger.logInfo(XProc4jConsts.NAME + " watching xml-node node:" + id);
                }
                Map<String, XmlNode> next = new HashMap<>();
                JdbcProcedureParser.resolveEmbedIdNode(node, next);
                for (Map.Entry<String, XmlNode> entry : next.entrySet()) {
                    ret.put(entry.getKey(), entry.getValue());
                    if (!entry.getKey().equals(id)) {
                        String childId = id + "." + entry.getKey();
                        if (needNotifyChange) {
                            logger.logInfo(XProc4jConsts.NAME + " watching xml-node node-child:" + childId);
                        }
                        ret.put(childId, entry.getValue());
                    }
                }
            }
            if (!ret.isEmpty()) {
                nodeMap.putAll(ret);
                if (needNotifyChange) {
                    notifyChange(ret);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public Map<String, XmlNode> parseResources() {
        return new LinkedHashMap<>(nodeMap);
    }
}
