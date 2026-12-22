package i2f.environment.impl;

import i2f.environment.std.IEnvironment;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * @author Ice2Faith
 * @date 2024/8/9 11:08
 * @desc
 */
public class ListableDelegateEnvironment implements IEnvironment {
    protected CopyOnWriteArrayList<IEnvironment> list = new CopyOnWriteArrayList<>();

    {
        list.add(SystemAdditionalEnvironment.INSTANCE);
    }

    @Override
    public String getProperty(String name) {
        for (IEnvironment env : list) {
            String prop = env.getProperty(name);
            if (prop != null) {
                return prop;
            }
        }
        return null;
    }

    @Override
    public List<String> getPropertyNames() {
        Set<String> ret = new LinkedHashSet<>();
        ArrayList<IEnvironment> arr = new ArrayList<>(list);
        int size = arr.size();
        for (int i = size - 1; i >= 0; i--) {
            ret.addAll(arr.get(i).getPropertyNames());
        }
        return new ArrayList<>(ret);
    }
}
