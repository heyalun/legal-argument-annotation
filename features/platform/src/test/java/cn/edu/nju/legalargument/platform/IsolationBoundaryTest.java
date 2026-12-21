package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 模块边界静态守卫（v1.16；ISO-05/06、FR-F16-07、设计 §2.7.3）：
 *
 * <ul>
 *   <li>input / proposition / relation-render 只依赖自身包与共享 argument-core，互不导入、不导入 platform
 *       （正式/教学代码禁止互相导入，标注各域 likewise 隔离）；
 *   <li>argument-core 为纯计算：只依赖 java.*（不含 java.sql），不引入数据库 / HTTP / Web 框架。
 * </ul>
 * 仅扫描源码 import 行；新增跨域依赖会在本测试失败，须回到契约/分工决定归属。
 */
class IsolationBoundaryTest {

  private static Path repoRoot() {
    Path p = Path.of("").toAbsolutePath();
    while (p != null && !(Files.isDirectory(p.resolve("features")) && Files.isDirectory(p.resolve("argument-core")))) {
      p = p.getParent();
    }
    assertNotNull(p, "应能从测试工作目录定位仓库根（含 features/ 与 argument-core/）");
    return p;
  }

  private static List<Path> javaFiles(Path dir) throws IOException {
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> s = Files.walk(dir)) {
      return s.filter(x -> x.toString().endsWith(".java")).sorted().toList();
    }
  }

  private static List<String> importsOf(Path file) throws IOException {
    List<String> out = new ArrayList<>();
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      String t = line.trim();
      if (t.startsWith("import ")) {
        out.add(t);
      }
    }
    return out;
  }

  @Test
  void formalDomainModulesDoNotImportEachOtherOrPlatform() throws IOException {
    Path root = repoRoot();
    Map<String, String> modules = new LinkedHashMap<>();
    modules.put("features/input", "cn.edu.nju.legalargument.input");
    modules.put("features/proposition", "cn.edu.nju.legalargument.proposition");
    modules.put("features/relation-render", "cn.edu.nju.legalargument.relationrender");
    List<String> violations = new ArrayList<>();
    for (var entry : modules.entrySet()) {
      String ownPackage = entry.getValue();
      for (Path file : javaFiles(root.resolve(entry.getKey()).resolve("src/main/java"))) {
        for (String imp : importsOf(file)) {
          boolean staticImport = imp.startsWith("import static ");
          String fq =
              imp.substring((staticImport ? "import static " : "import ").length())
                  .replace(";", "")
                  .trim();
          if (!fq.startsWith("cn.edu.nju.legalargument.")) {
            continue;
          }
          boolean allowed = fq.startsWith("cn.edu.nju.legalargument.core.");
          // 允许自身域包（含 static import 到类成员）
          if (fq.startsWith(ownPackage + ".") || fq.equals(ownPackage)) {
            allowed = true;
          }
          // 静态导入可能只写到类名，不落到成员：去掉最后一个成员名再比较
          if (!allowed && staticImport) {
            int dot = fq.lastIndexOf('.');
            if (dot > 0 && fq.substring(0, dot).startsWith(ownPackage)) {
              allowed = true;
            }
          }
          if (!allowed) {
            violations.add(
                root.relativize(file).toString().replace('\\', '/') + " → " + fq);
          }
        }
      }
    }
    assertTrue(
        violations.isEmpty(),
        "模块只可依赖自身包与 argument-core（不得跨域或导入 platform，ISO-05/06）：" + violations);
  }

  @Test
  void argumentCoreDependsOnlyOnPureJavaWithoutSqlOrHttp() throws IOException {
    Path root = repoRoot();
    List<Path> files = javaFiles(root.resolve("argument-core").resolve("src/main/java"));
    assertFalse(files.isEmpty(), "argument-core 应有源码文件");
    List<String> violations = new ArrayList<>();
    for (Path file : files) {
      for (String imp : importsOf(file)) {
        String fq = imp.substring(imp.indexOf("import ") + "import ".length())
            .replace("static ", "")
            .replace(";", "")
            .trim();
        boolean ok =
            fq.startsWith("java.")
                && !fq.startsWith("java.sql.")
                && !fq.startsWith("javax.");
        if (!ok) {
          violations.add(root.relativize(file).toString().replace('\\', '/') + " → " + fq);
        }
      }
    }
    assertTrue(
        violations.isEmpty(),
        "argument-core 仅依赖 java.*（不含 java.sql / 框架 / HTTP，ISO-05/06）：" + violations);
  }

  @Test
  void noFormalDomainDeclaresTeachingPackage() throws IOException {
    Path root = repoRoot();
    List<String> violations = new ArrayList<>();
    for (String module : List.of("features/input", "features/proposition", "features/relation-render")) {
      for (Path file : javaFiles(root.resolve(module).resolve("src/main/java"))) {
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
          String t = line.trim();
          if (t.startsWith("package ") && t.contains(".teaching")) {
            violations.add(root.relativize(file).toString() + " → " + t);
          }
        }
      }
    }
    assertTrue(violations.isEmpty(), "正式标注域不得声明教学域包（ISO-06）：" + violations);
  }
}
