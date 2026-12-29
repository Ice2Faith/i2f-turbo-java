package i2f.tools.source.copier;

import i2f.io.file.FileUtil;
import i2f.io.stream.StreamUtil;
import i2f.match.regex.RegexPattens;
import i2f.match.regex.RegexUtil;
import i2f.match.regex.data.RegexMatchItem;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.serialize.str.json.impl.JsonGenerator;
import i2f.text.StringUtils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * @author Ice2Faith
 * @date 2024/6/28 8:34
 * @desc
 */
public class JavaSourceCodeCopier {
    public static void main(String[] args) throws IOException {
        args = new String[]{
                "-s",
                "D:\\IDEA_ROOT\\DevCenter\\i2f-turbo\\i2f-turbo-java",
                "-c",
                "D:\\IDEA_ROOT\\DevCenter\\i2f-turbo\\i2f-turbo-java\\i2f-springboot\\i2f-springboot-ops-starter",
                "-o",
                ".\\runtime\\main"
        };
        FileUtil.delete(new File(".\\runtime\\main"));

        List<File> searchPath = new LinkedList<>();
        List<File> beginFile = new LinkedList<>();
        File outputDir = new File("./output/src");
        char state = 0;
        for (int i = 0; i < args.length; i++) {
            String item = args[i].trim();
            if (item.startsWith("\"") || item.startsWith("'")) {
                item = unescape(item);
            }
            if (item.isEmpty()) {
                continue;
            }
            if (item.equals("-s")) {
                state = 's';
                continue;
            } else if (item.equals("-c")) {
                state = 'c';
                continue;
            } else if (item.equals("-o")) {
                state = 'o';
                continue;
            }
            if (state == 's') {
                System.out.println("search file(directory): " + item);
                searchPath.add(new File(item));
            } else if (state == 'c') {
                System.out.println("copy file(directory): " + item);
                beginFile.add(new File(item));
            } else if (state == 'o') {
                System.out.println("output directory: " + item);
                outputDir = new File(item);
            }
        }
        if (searchPath.isEmpty() || beginFile.isEmpty()) {
            System.out.println("\tjava source code copier\n" +
                    "------------------------------------------\n" +
                    "please input args:\n" +
                    "\t -s [...searchFiles] -c [...copyFiles] -o [...outputDir]\n" +
                    "\t\t searchFiles: search java source files(directories)\n" +
                    "\t\t copyFiles: which java source files(directories) want copy\n" +
                    "\t\t outputDir: save source code directory\n" +
                    "\t such as:\n" +
                    "\t\t -s ./java-src C:/java/project/src -c ./java-src/reflect-util/src ./java-src/collection-util -o ./output/src\n"
            );
            return;
        }
        copy(outputDir, searchPath, beginFile);
    }

    public static void test() throws IOException {
        Map<String, File> map = new LinkedHashMap<>();
        copy(map, Arrays.asList(
                        new File(".")
                ),
                Arrays.asList(
                        new File(".\\i2f-jdk\\i2f-bql\\src\\main\\java")
                )
        );
        saveToDir(new File("./copy/src"), map);
        System.out.println("ok");
    }

    public static String unescape(String str) {
        if (str == null) {
            return null;
        }
        String item = str;
        if (str.startsWith("\"") || str.startsWith("'")) {
            item = str.substring(1, str.length() - 1);
        }
        item = item.replaceAll("\\\\\\\\", "\\\\");
        item = item.replaceAll("\\\\n", "\n");
        item = item.replaceAll("\\\\r", "\r");
        item = item.replaceAll("\\\\t", "\t");
        item = item.replaceAll("\\\\\"", "\"");
        item = item.replaceAll("\\\\'", "'");
        return item;
    }


    public static void copy(File saveDir, List<File> searchPath, List<File> beginFile) throws IOException {
        Map<String, File> map = new LinkedHashMap<>();
        copy(map, searchPath, beginFile);
        saveToDir(saveDir, map);
    }

    public static void saveToDir(File saveDir, Map<String, File> map) throws IOException {
        Set<String> resourceDirs = new LinkedHashSet<>();
        File saveJavaDir = new File(saveDir, "java");
        for (Map.Entry<String, File> entry : map.entrySet()) {
            String key = entry.getKey();
            key = key.replaceAll("\\.", "/");
            key = key + ".java";
            File saveFile = new File(saveJavaDir, key);
            File srcFile = entry.getValue();
            FileUtil.copy(saveFile, srcFile);
            String srcFullPath = new File(srcFile.getAbsolutePath()).getAbsolutePath();
            srcFullPath = srcFullPath.replace("\\", "/");
            int idx = srcFullPath.lastIndexOf("/src/main/java/");
            if (idx >= 0) {
                srcFullPath = srcFullPath.substring(0, idx);
                String resourcePath = srcFullPath + "/src/main/resources";
                resourceDirs.add(resourcePath);
            }
        }

        // 保存资源文件，主要是SPI文件
        File saveResourcesDir = new File(saveDir, "resources");
        saveResourceToDir(resourceDirs, saveResourcesDir);
    }

    public static void saveResourceToDir(Collection<String> srcPaths, File saveDir) throws IOException {
        for (String srcPath : srcPaths) {
            File srcFile = new File(srcPath);
            saveResourceToDirNext(srcFile, "/", saveDir);
        }
    }

    public static void saveResourceToDirNext(File srcFile, String prefix, File saveDir) throws IOException {
        if (!srcFile.exists()) {
            return;
        }
        if (srcFile.isDirectory()) {
            File[] files = srcFile.listFiles();
            if (files == null) {
                return;
            }
            for (File file : files) {
                if (file.isDirectory()) {
                    saveResourceToDirNext(file, prefix + "/" + file.getName(), saveDir);
                } else {
                    saveResourceToDirNext(file, prefix, saveDir);
                }
            }
        }
        if (srcFile.isFile()) {
            File saveFile = new File(saveDir, prefix + "/" + srcFile.getName());
            if (saveFile.exists()) {
                if (mergeSpiFile(srcFile, saveFile)) {
                    return;
                }
                if (mergeSpringAutoconfigurationImportsFile(srcFile, saveFile)) {
                    return;
                }
                if (mergeSpringFactoriesFile(srcFile, saveFile)) {
                    return;
                }
                if (mergeSpringConfigurationMetadataFile(srcFile, saveFile)) {
                    return;
                }
                // 文件已存在，直接重命名
                int count = 1;
                while (count >= 0) {
                    saveFile = new File(saveDir, prefix + "/" + srcFile.getName() + "." + count);
                    if (!saveFile.exists()) {
                        FileUtil.copy(saveFile, srcFile);
                        break;
                    }
                    count++;
                    if (count >= 10000) {
                        System.err.println("fail copy src file: " + srcFile.getAbsolutePath());
                        break;
                    }
                }
            } else {
                FileUtil.copy(saveFile, srcFile);
            }
        }
    }

    public static boolean mergeSpiFile(File srcFile, File saveFile) throws IOException {
        // META-INF/services/java.sql.Driver
        String absolutePath = new File(saveFile.getAbsolutePath()).getAbsolutePath();
        absolutePath = absolutePath.replace("\\", "/");
        int idx = absolutePath.lastIndexOf("/META-INF/services/");
        if (idx < 0) {
            return false;
        }
        String spiName = absolutePath.substring(idx + "/META-INF/services/".length());
        // 不是 Spi 文件
        if (spiName.contains("/")) {
            return false;
        }
        String name = saveFile.getName();
        idx = name.lastIndexOf(".");
        String suffix = "";
        if (idx >= 0) {
            suffix = name.substring(idx + 1);
        }
        if (suffix.isEmpty()) {
            return false;
        }
        // 最后一级不是规范类名
        if (!StringUtils.toPascal(suffix).equals(suffix)) {
            return false;
        }
        Set<String> set = new LinkedHashSet<>();
        File[] files = {
                saveFile, srcFile
        };
        for (File file : files) {
            String[] arr = StreamUtil.readString(file).split("\n");
            for (String item : arr) {
                item = item.trim();
                if (item.isEmpty()) {
                    continue;
                }
                set.add(item);
            }
        }

        StreamUtil.writeString(String.join("\n", set), saveFile);

        return true;
    }

    public static boolean mergeSpringAutoconfigurationImportsFile(File srcFile, File saveFile) throws IOException {
        // org.springframework.boot.autoconfigure.AutoConfiguration.imports
        // org.springframework.context.ApplicationListener.imports
        String name = saveFile.getName();
        if (!Arrays.asList(
                "org.springframework.boot.autoconfigure.AutoConfiguration.imports",
                "org.springframework.context.ApplicationListener.imports"
        ).contains(name)) {
            return false;
        }

        Set<String> set = new LinkedHashSet<>();
        File[] files = {
                saveFile, srcFile
        };
        for (File file : files) {
            String[] arr = StreamUtil.readString(file).split("\n");
            for (String item : arr) {
                item = item.trim();
                if (item.isEmpty()) {
                    continue;
                }
                set.add(item);
            }
        }

        StreamUtil.writeString(String.join("\n", set), saveFile);

        return true;
    }

    public static boolean mergeSpringFactoriesFile(File srcFile, File saveFile) throws IOException {
        // spring.factories
        String name = saveFile.getName();
        if (!"spring.factories".equals(name)) {
            return false;
        }
        Properties saveProps = new Properties();
        saveProps.load(new FileInputStream(saveFile));

        Properties srcProps = new Properties();
        srcProps.load(new FileInputStream(srcFile));

        Map<String, LinkedHashSet<String>> merge = new LinkedHashMap<>();

        Properties[] properties = {
                saveProps, srcProps
        };

        for (Properties prop : properties) {
            for (String key : prop.stringPropertyNames()) {
                String val = (String) prop.get(key);
                val = val.trim();
                String[] arr = val.split("\\s*,\\s*");
                for (String item : arr) {
                    item = item.trim();
                    if (item.isEmpty()) {
                        continue;
                    }
                    LinkedHashSet<String> set = merge.computeIfAbsent(key, k -> new LinkedHashSet<>());
                    set.add(item);
                }
            }
        }


        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(saveFile), StandardCharsets.UTF_8))) {
            for (Map.Entry<String, LinkedHashSet<String>> entry : merge.entrySet()) {
                writer.write(entry.getKey());
                writer.write("=\\");
                writer.newLine();

                LinkedHashSet<String> list = entry.getValue();
                int index = 0;
                for (String item : list) {
                    if (index >= 1) {
                        writer.write(",\\");
                        writer.write("\n");
                    }
                    writer.write("\t");
                    writer.write(item);
                    index++;
                }

                writer.newLine();
            }
        }

        return true;
    }

    public static boolean mergeSpringConfigurationMetadataFile(File srcFile, File saveFile) throws IOException {
        // additional-spring-configuration-metadata.json
        String name = saveFile.getName();
        if (!"additional-spring-configuration-metadata.json".equals(name)) {
            return false;
        }

        Json2Serializer serializer = new Json2Serializer();
        JsonGenerator generator = new JsonGenerator();
        generator.setNullExclude(true);
        generator.setPretty(true);
        generator.setIncludeTransient(false);
        serializer.setGenerator(generator);

        Map<String, Object> merge = new HashMap<>();

        File[] files = {
                saveFile, srcFile
        };

        for (File file : files) {
            String json = StreamUtil.readString(file);
            Map<String, Object> map = serializer.deserializeAsMap(json);
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                Object obj = merge.get(entry.getKey());
                if (obj == null) {
                    merge.put(entry.getKey(), entry.getValue());
                } else {
                    if (obj instanceof Map) {
                        Map<?, ?> m = (Map<?, ?>) obj;
                        m.putAll((Map) entry.getValue());
                    } else if (obj instanceof Collection) {
                        Collection<?> c = (Collection<?>) obj;
                        c.addAll((Collection) entry.getValue());
                    } else {
                        merge.put(entry.getKey(), entry.getValue());
                    }
                }
            }
        }

        Map<String, Object> ret = new LinkedHashMap<>();
        // 处理重复的项
        for (Map.Entry<String, Object> entry : merge.entrySet()) {
            Object val = entry.getValue();
            if (!(val instanceof Collection)) {
                ret.put(entry.getKey(), entry.getValue());
                continue;
            }
            Set<String> names = new LinkedHashSet<>();
            List<Object> saveList = new ArrayList<>();

            Collection<?> col = (Collection<?>) val;
            for (Object item : col) {
                boolean resolved = false;
                if (item instanceof Map) {
                    Map<?, ?> map = (Map<?, ?>) item;
                    Object objName = map.get("name");
                    if (objName instanceof CharSequence) {
                        String mapName = String.valueOf(objName);
                        if (names.contains(mapName)) {
                            // 已存在，跳过
                            resolved = true;
                        } else {
                            saveList.add(item);
                            names.add(mapName);
                            resolved = true;
                        }
                    }
                }
                if (!resolved) {
                    saveList.add(item);
                }
            }
            ret.put(entry.getKey(), saveList);
        }


        String json = serializer.serialize(ret);
        StreamUtil.writeString(json, saveFile);

        return true;
    }

    public static void copy(Map<String, File> map, List<File> searchPath, List<File> beginFile) throws IOException {
        Map<String, File> codeMap = new LinkedHashMap<>();
        search(codeMap, searchPath);

        LinkedList<File> queue = new LinkedList<>();
        Set<File> processSet = new LinkedHashSet<>();

        Map<String, File> beginMap = new LinkedHashMap<>();
        search(beginMap, beginFile);
        map.putAll(beginMap);

        queue.addAll(beginMap.values());

        while (!queue.isEmpty()) {
            File file = queue.removeFirst();
            if (processSet.contains(file)) {
                continue;
            }
            if (!file.exists()) {
                continue;
            }
            if (!file.isFile()) {
                continue;
            }
            processSet.add(file);
            String str = FileUtil.loadTxtFile(file);
            // 移除注释
            str = RegexUtil.replace(str, RegexPattens.SINGLE_LINE_COMMENT_REGEX, "\n");
            str = RegexUtil.replace(str, RegexPattens.MULTI_LINE_COMMENT_REGEX, " ");

            String[] lines = str.split("\n");
            String packageName = "";
            Set<String> importList = new LinkedHashSet<>();
            int bodyIndex = 0;
            // 处理导入包
            for (int i = 0; i < lines.length; i++) {
                bodyIndex = i;
                String line = lines[i].trim();
                if (line.startsWith("package")) {
                    String[] arr = line.split("\\s+");
                    if (arr.length >= 2) {
                        packageName = arr[1];
                        if (packageName.endsWith(";")) {
                            packageName = packageName.substring(0, packageName.length() - 1);
                        }
                        importList.add(packageName + ".*");
                    }
                } else if (line.startsWith("import")) {
                    String[] arr = line.split("\\s+");
                    if (arr.length >= 2) {
                        String importName = arr[1];
                        // 静态引入
                        if (importName.startsWith("static")) {
                            importName = importName.replaceAll("^static\\s+", "");
                        }
                        if (importName.endsWith(";")) {
                            importName = importName.substring(0, importName.length() - 1);
                        }
                        importList.add(importName);
                        fillPossibleInnerClass(importName, importList);
                    }
                } else if (line.startsWith("public")) {
                    break;
                } else if (line.startsWith("class")) {
                    break;
                } else if (line.startsWith("interface")) {
                    break;
                } else if (line.startsWith("enum")) {
                    break;
                } else if (line.startsWith("record")) {
                    break;
                }
            }

            // 处理全限定名直接写的情况
            for (int i = bodyIndex; i < lines.length; i++) {
                String line = lines[i];
                List<RegexMatchItem> list = RegexUtil.regexFinds(line, RegexPattens.DECLARE_FULL_NAME_REGEX);
                for (RegexMatchItem item : list) {
                    String importName = item.getMatchStr();
                    if (!importName.contains(".")) {
                        continue;
                    }
                    importList.add(importName);
                    fillPossibleInnerClass(importName, importList);
                }
            }

            // 同包下面不用导入问题
            File dir = file.getParentFile();
            File[] files = dir.listFiles();
            if (files != null) {
                for (File item : files) {
                    if (!item.isFile()) {
                        continue;
                    }
                    String name = item.getName();
                    if (!name.endsWith(".java")) {
                        continue;
                    }
                    String simpleName = name.substring(0, name.length() - ".java".length());
                    if (!str.contains(simpleName)) {
                        continue;
                    }
                    if (RegexUtil.regexFinds(str, "\\b" + simpleName + "\\b", 1).isEmpty()) {
                        continue;
                    }
                    String fullName = packageName + "." + simpleName;
                    if (fullName.startsWith(".")) {
                        fullName = fullName.substring(1);
                    }
                    importList.add(fullName);
                }
            }

            for (String item : importList) {
                if (item.startsWith("java.")) {
                    continue;
                }
                if (item.startsWith("javax.")) {
                    continue;
                }
                if (item.startsWith("jakarta.")) {
                    continue;
                }
                if (item.endsWith(".*")) {
                    String prefix = item.substring(0, item.length() - 1);
                    for (Map.Entry<String, File> entry : codeMap.entrySet()) {
                        String key = entry.getKey();
                        if (key.startsWith(prefix)) {
                            String suffix = key.substring(prefix.length());
                            if (!suffix.contains(".")) {
                                queue.add(entry.getValue());
                                map.put(entry.getKey(), entry.getValue());
                            }
                        }
                    }
                } else {
                    File code = codeMap.get(item);
                    if (code != null) {
                        queue.add(code);
                        map.put(item, code);
                    }
                }
            }

        }
    }

    public static void fillPossibleInnerClass(String importName, Set<String> importList) {
        if (importName == null || importName.isEmpty()) {
            return;
        }
        for (int j = 0; j < 3; j++) {
            // 处理内部类情况，最多解析三层
            int idx = importName.lastIndexOf(".");
            if (idx <= 0) {
                break;
            }
            importName = importName.substring(0, idx);
            importList.add(importName);
        }
    }

    public static void search(Map<String, File> codeMap, List<File> searchPath) {
        for (File file : searchPath) {
            searchNext(codeMap, file);
        }
    }

    public static void searchNext(Map<String, File> codeMap, File file) {
        if (!file.exists()) {
            return;
        }
        if (file.isFile()) {
            if (!file.getName().endsWith(".java")) {
                return;
            }

            String path = file.getAbsolutePath();
            path = path.replaceAll("\\\\", "/");

            int idx = path.lastIndexOf("/src/main/java/");
            if (idx >= 0) {
                path = path.substring(idx + 1 + "/src/main/java".length());
            } else {
                path = file.getName();
            }

            path = path.substring(0, path.length() - ".java".length());

            path = path.replaceAll("/", ".");
            codeMap.put(path, file);
        }
        if (file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null) {
                for (File item : files) {
                    searchNext(codeMap, item);
                }
            }
        }
    }
}
