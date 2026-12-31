import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Сверяет байткод плагина с другим classpath API (например, paper-api 26.3).
 * <p>
 * Javac проверяет исходники, а сервер грузит уже собранные классы: метод, который в новой версии
 * поменял тип возврата или переехал в другой класс, компилируется, но падает с NoSuchMethodError.
 * Поэтому для каждого класса плагина проверяется:
 * <ul>
 *   <li>каждый класс, на который он ссылается, существует;</li>
 *   <li>каждое поле и метод (имя + дескриптор) находится по иерархии так же, как это сделает JVM;</li>
 *   <li>вызов метода интерфейса не стал вызовом метода класса и наоборот (IncompatibleClassChangeError);</li>
 *   <li>у конкретных классов нет нереализованных абстрактных методов API (AbstractMethodError).</li>
 * </ul>
 * Пакеты необязательных интеграций (DisplayLib, WorldGuard) пропускаются: без плагина они не загружаются.
 * Аргументы: каталоги классов плагина; classpath API.
 */
public final class ApiCheck {

    /** Необязательные зависимости: их классы на проверяемом сервере могут отсутствовать. */
    private static final List<String> OPTIONAL = java.util.Arrays.stream(
                    System.getProperty("apicheck.optional", "padej/,com/sk89q/").split(","))
            .filter(s -> !s.isBlank()).toList();

    private final Map<String, ClassModel> cache = new HashMap<>();
    private final Set<String> missing = new HashSet<>();
    private final List<Path> ownDirs = new ArrayList<>();
    private final List<JarFile> jars = new ArrayList<>();
    private final Set<String> problems = new TreeSet<>();

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("ApiCheck <каталоги классов> <classpath API>");
            System.exit(2);
        }
        ApiCheck check = new ApiCheck();
        for (String p : args[0].split(File.pathSeparator)) if (!p.isBlank()) check.ownDirs.add(Path.of(p));
        for (String p : args[1].split(File.pathSeparator)) {
            if (!p.isBlank() && p.endsWith(".jar") && new File(p).isFile()) check.jars.add(new JarFile(p));
        }
        int classes = check.run();
        if (check.problems.isEmpty()) {
            System.out.println("ApiCheck: " + classes + " классов плагина совместимы с API.");
            return;
        }
        System.err.println("ApiCheck: несовместимости с API (" + check.problems.size() + "):");
        for (String p : check.problems) System.err.println("  " + p);
        System.exit(1);
    }

    private int run() throws IOException {
        List<String> own = new ArrayList<>();
        for (Path dir : ownDirs) {
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> s = Files.walk(dir)) {
                s.filter(f -> f.toString().endsWith(".class")).forEach(f -> {
                    String rel = dir.relativize(f).toString().replace('\\', '/');
                    own.add(rel.substring(0, rel.length() - ".class".length()));
                });
            }
        }
        for (String name : own) checkClass(name);
        return own.size();
    }

    // ---------- Проверки ----------

    private void checkClass(String name) {
        ClassModel cm = load(name);
        if (cm == null) return;
        String where = name.replace('/', '.');
        for (PoolEntry e : cm.constantPool()) {
            if (e instanceof ClassEntry ce) {
                String target = elementType(ce.asInternalName());
                if (target != null && !optional(target) && load(target) == null) {
                    problems.add(where + ": нет класса " + target.replace('/', '.'));
                }
            } else if (e instanceof MemberRefEntry ref) {
                checkMember(where, ref);
            }
        }
        checkAbstract(where, cm);
    }

    private void checkMember(String where, MemberRefEntry ref) {
        String owner = ref.owner().asInternalName();
        if (owner.startsWith("[")) return; // clone() у массивов
        if (optional(owner)) return;
        // Сигнатурно-полиморфные методы (invokeExact и т. п.) не имеют фиксированного дескриптора.
        if (owner.equals("java/lang/invoke/MethodHandle") || owner.equals("java/lang/invoke/VarHandle")) return;
        ClassModel cm = load(owner);
        if (cm == null) return; // о самом классе уже сообщено
        String name = ref.name().stringValue();
        String desc = ref.type().stringValue();
        String what = owner.replace('/', '.') + "." + name + desc;
        if (ref instanceof FieldRefEntry) {
            if (findField(owner, name, desc, new HashSet<>()) == null) problems.add(where + ": нет поля " + what);
            return;
        }
        boolean isInterface = cm.flags().has(AccessFlag.INTERFACE);
        if (ref instanceof MethodRefEntry && isInterface) {
            problems.add(where + ": " + owner.replace('/', '.') + " стал интерфейсом (вызов " + name + ")");
            return;
        }
        if (ref instanceof InterfaceMethodRefEntry && !isInterface) {
            problems.add(where + ": " + owner.replace('/', '.') + " больше не интерфейс (вызов " + name + ")");
            return;
        }
        if (findMethod(owner, name, desc, new HashSet<>()) == null) problems.add(where + ": нет метода " + what);
    }

    /** Конкретный класс плагина должен реализовать все абстрактные методы своих API-предков. */
    private void checkAbstract(String where, ClassModel cm) {
        if (cm.flags().has(AccessFlag.ABSTRACT) || cm.flags().has(AccessFlag.INTERFACE)) return;
        Map<String, String> abstracts = new HashMap<>(); // имя+дескриптор → где объявлен
        collectAbstract(cm.thisClass().asInternalName(), abstracts, new HashSet<>());
        for (Map.Entry<String, String> a : abstracts.entrySet()) {
            int split = a.getKey().indexOf('(');
            String name = a.getKey().substring(0, split);
            String desc = a.getKey().substring(split);
            String[] impl = findConcrete(cm.thisClass().asInternalName(), name, desc);
            if (impl == null) {
                problems.add(where + ": не реализован " + a.getValue().replace('/', '.') + "." + name + desc);
            }
        }
    }

    private void collectAbstract(String cls, Map<String, String> out, Set<String> seen) {
        if (!seen.add(cls) || optional(cls)) return;
        ClassModel cm = load(cls);
        if (cm == null) return;
        for (MethodModel m : cm.methods()) {
            if (m.flags().has(AccessFlag.ABSTRACT)) {
                out.putIfAbsent(m.methodName().stringValue() + m.methodType().stringValue(), cls);
            }
        }
        cm.superclass().ifPresent(s -> collectAbstract(s.asInternalName(), out, seen));
        for (ClassEntry i : cm.interfaces()) collectAbstract(i.asInternalName(), out, seen);
    }

    /** Конкретная реализация: в цепочке суперклассов или default-метод в интерфейсах. */
    private String[] findConcrete(String cls, String name, String desc) {
        for (String c = cls; c != null; ) {
            ClassModel cm = load(c);
            if (cm == null) break;
            for (MethodModel m : cm.methods()) {
                if (!m.flags().has(AccessFlag.ABSTRACT) && m.methodName().equalsString(name)
                        && m.methodType().equalsString(desc)) return new String[]{c};
            }
            c = cm.superclass().map(ClassEntry::asInternalName).orElse(null);
        }
        return findDefault(cls, name, desc, new HashSet<>());
    }

    private String[] findDefault(String cls, String name, String desc, Set<String> seen) {
        if (!seen.add(cls)) return null;
        ClassModel cm = load(cls);
        if (cm == null) return null;
        if (cm.flags().has(AccessFlag.INTERFACE)) {
            for (MethodModel m : cm.methods()) {
                if (!m.flags().has(AccessFlag.ABSTRACT) && !m.flags().has(AccessFlag.STATIC)
                        && m.methodName().equalsString(name) && m.methodType().equalsString(desc)) return new String[]{cls};
            }
        }
        Optional<ClassEntry> sup = cm.superclass();
        if (sup.isPresent()) {
            String[] r = findDefault(sup.get().asInternalName(), name, desc, seen);
            if (r != null) return r;
        }
        for (ClassEntry i : cm.interfaces()) {
            String[] r = findDefault(i.asInternalName(), name, desc, seen);
            if (r != null) return r;
        }
        return null;
    }

    // ---------- Разрешение членов (как в JVMS 5.4.3) ----------

    private String findField(String cls, String name, String desc, Set<String> seen) {
        if (!seen.add(cls)) return null;
        ClassModel cm = load(cls);
        if (cm == null) return null;
        if (cm.fields().stream().anyMatch(f -> f.fieldName().equalsString(name) && f.fieldType().equalsString(desc))) {
            return cls;
        }
        for (ClassEntry i : cm.interfaces()) {
            String r = findField(i.asInternalName(), name, desc, seen);
            if (r != null) return r;
        }
        return cm.superclass().map(s -> findField(s.asInternalName(), name, desc, seen)).orElse(null);
    }

    private String findMethod(String cls, String name, String desc, Set<String> seen) {
        // Сначала цепочка суперклассов, затем все суперинтерфейсы.
        for (String c = cls; c != null; ) {
            ClassModel cm = load(c);
            if (cm == null) break;
            if (hasMethod(cm, name, desc)) return c;
            c = cm.superclass().map(ClassEntry::asInternalName).orElse(null);
        }
        return findInInterfaces(cls, name, desc, seen);
    }

    private String findInInterfaces(String cls, String name, String desc, Set<String> seen) {
        if (!seen.add(cls)) return null;
        ClassModel cm = load(cls);
        if (cm == null) return null;
        if (cm.flags().has(AccessFlag.INTERFACE) && hasMethod(cm, name, desc)) return cls;
        for (ClassEntry i : cm.interfaces()) {
            String r = findInInterfaces(i.asInternalName(), name, desc, seen);
            if (r != null) return r;
        }
        return cm.superclass().map(s -> findInInterfaces(s.asInternalName(), name, desc, seen)).orElse(null);
    }

    private static boolean hasMethod(ClassModel cm, String name, String desc) {
        for (MethodModel m : cm.methods()) {
            if (m.methodName().equalsString(name) && m.methodType().equalsString(desc)) return true;
        }
        return false;
    }

    // ---------- Загрузка классов ----------

    private static boolean optional(String internalName) {
        for (String p : OPTIONAL) if (internalName.startsWith(p)) return true;
        return false;
    }

    /** Тип элемента для дескриптора массива ("[[Lfoo/Bar;" → "foo/Bar"); примитивные массивы — null. */
    private static String elementType(String name) {
        if (!name.startsWith("[")) return name;
        String s = name.replaceFirst("^\\[+", "");
        return s.startsWith("L") && s.endsWith(";") ? s.substring(1, s.length() - 1) : null;
    }

    private ClassModel load(String internalName) {
        ClassModel cached = cache.get(internalName);
        if (cached != null || missing.contains(internalName)) return cached;
        byte[] bytes = read(internalName + ".class");
        if (bytes == null) {
            missing.add(internalName);
            return null;
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        cache.put(internalName, cm);
        return cm;
    }

    private byte[] read(String resource) {
        try {
            for (Path dir : ownDirs) {
                Path f = dir.resolve(resource);
                if (Files.isRegularFile(f)) return Files.readAllBytes(f);
            }
            for (JarFile jar : jars) {
                var entry = jar.getEntry(resource);
                if (entry != null) {
                    try (InputStream in = jar.getInputStream(entry)) {
                        return in.readAllBytes();
                    }
                }
            }
            // Классы JDK (на сервере 26.x — Java 25, на которой и запускается проверка).
            try (InputStream in = ClassLoader.getSystemResourceAsStream(resource)) {
                return in == null ? null : in.readAllBytes();
            }
        } catch (IOException e) {
            throw new RuntimeException(resource, e);
        }
    }
}
