package i2f.lru;

/**
 * @author Ice2Faith
 * @date 2026/12/18 14:00
 * @desc 将一个值，包装成引用比较对象
 * 从而改变对象的比较逻辑，可以用在 Map,Set中
 * 以达成特殊场景下的按引用去重逻辑
 */
public class IdentityValue<T> {
    public static final IdentityValue<?> NULL = new IdentityValue<>(null);
    private final T target;

    private IdentityValue(T target) {
        this.target = target;
    }
    
    @SuppressWarnings("unchecked")
    public IdentityValue<T> of(T target) {
        if (target == null) {
            return (IdentityValue<T>) NULL;
        }
        return new IdentityValue<>(target);
    }

    public T get() {
        return target;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof IdentityValue)) {
            return false;
        }
        IdentityValue<?> that = (IdentityValue<?>) o;
        // 这里必须使用 == 而不是 equals
        // 因为本类就是要实现引用比较
        return this.target == that.target;
    }

    @Override
    public int hashCode() {
        // 使用和 IdentityHashMap 同款逻辑，保证兼容性
        return System.identityHashCode(target);
    }

    @Override
    public String toString() {
        return "IdentityValue{" +
                "target=" + target +
                '}';
    }
}
