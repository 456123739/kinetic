import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 在重映射后的 JAR 内做「方法引用可解析性」校验：
 * 若调用点使用 SRG 名（m_xxxx_ / f_xxxx_），但按类层次在【本 JAR 内】无法解析，
 * 且该类型没有指向 JAR 之外的父类型（即不可能来自 vanilla/依赖），则判定为
 * reobf 只改调用点、漏改声明的真实不一致 —— 运行时必抛 NoSuchMethodError。
 */
public final class ModRefCheck {
    private static final Pattern SRG = Pattern.compile("^[mf]_\\d+_$");
    record Info(String superName, List<String> interfaces, Set<String> methods, boolean isInterface) {}

    static final Map<String, Info> JAR = new HashMap<>();
    static final List<String[]> REFS = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Path jar = Paths.get(args[0]);
        String pkg = args.length > 1 ? args[1] : "com/kinetic/";

        try (var fs = FileSystems.newFileSystem(jar)) {
            for (Path root : fs.getRootDirectories()) {
                try (var stream = Files.walk(root)) {
                    for (Path p : (Iterable<Path>) stream.filter(x -> x.toString().endsWith(".class"))::iterator) {
                        byte[] data;
                        try { data = Files.readAllBytes(p); } catch (Exception e) { continue; }
                        ClassReader cr;
                        try { cr = new ClassReader(data); } catch (Exception e) { continue; }
                        String owner = cr.getClassName();
                        Set<String> methods = new HashSet<>();
                        final String[] sup = new String[1];
                        final List<String>[] ifaces = new List[1];
                        final boolean[] itf = new boolean[1];
                        cr.accept(new ClassVisitor(Opcodes.ASM9) {
                            @Override public void visit(int v, int acc, String n, String s, String sn, String[] i) {
                                sup[0] = sn; ifaces[0] = i == null ? List.of() : List.of(i);
                                itf[0] = (acc & Opcodes.ACC_INTERFACE) != 0;
                            }
                            @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                                methods.add(n + d);
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override public void visitMethodInsn(int op, String o, String n2, String d2, boolean i2) {
                                        if (o.startsWith(pkg)) REFS.add(new String[]{o, n2, d2, owner});
                                    }
                                };
                            }
                        }, 0);
                        JAR.put(owner, new Info(sup[0], ifaces[0], methods, itf[0]));
                    }
                }
            }
        }

        Map<String, List<String>> hits = new TreeMap<>();
        for (String[] r : REFS) {
            String owner = r[0], name = r[1], desc = r[2], from = r[3];
            if (!SRG.matcher(name).matches()) continue;
            Info info = JAR.get(owner);
            if (info == null) continue;
            if (resolve(owner, name + desc, new HashSet<>())) continue;   // 层次内可解析 → 正常
            if (hasExternalParent(owner, new HashSet<>())) continue;      // 可能来自 vanilla/依赖 → 无法判定，跳过
            hits.computeIfAbsent(owner, k -> new ArrayList<>())
                .add(String.format("%s%s   ← 调用方 %s", name, desc, from));
        }

        System.out.println(hits.isEmpty() ? "未发现真实的重映射不一致 ✓"
                : "发现 " + hits.size() + " 处真实不一致：");
        hits.forEach((owner, list) -> {
            System.out.println("  " + owner);
            list.stream().distinct().forEach(x -> System.out.println("      " + x));
        });
        System.out.println("\n扫描类: " + JAR.size() + "，引用: " + REFS.size());
    }

    static boolean resolve(String cn, String md, Set<String> seen) {
        if (cn == null || !seen.add(cn)) return false;
        Info info = JAR.get(cn);
        if (info == null) return false;
        if (info.methods().contains(md)) return true;
        if (resolve(info.superName(), md, seen)) return true;
        for (String i : info.interfaces()) if (resolve(i, md, seen)) return true;
        return false;
    }

    static boolean hasExternalParent(String cn, Set<String> seen) {
        if (cn == null || !seen.add(cn)) return false;
        Info info = JAR.get(cn);
        if (info == null) return true;                     // 该类型不在本 JAR → 外部
        // 注意：接口的 superName 恒为 java/lang/Object，不能据此判定“有外部父类”
        if (!info.isInterface()) {
            if (info.superName() != null && JAR.get(info.superName()) == null) return true;
            if (info.superName() != null && hasExternalParent(info.superName(), seen)) return true;
        }
        for (String i : info.interfaces()) if (hasExternalParent(i, seen)) return true;
        return false;
    }
}
