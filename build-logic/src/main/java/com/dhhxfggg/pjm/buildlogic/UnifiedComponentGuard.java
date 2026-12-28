package com.dhhxfggg.pjm.buildlogic;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 统一组件守卫（E5）：UI 代码不得直接引用 Material 的原生控件。
 *
 * <p>白名单按相对 uiSourceDir 根的路径匹配（防任意目录下同名文件绕过），
 * 并同时拦截 import 别名与全限定名调用两种绕过方式。
 */
public abstract class UnifiedComponentGuard extends DefaultTask {
    @InputDirectory
    public abstract DirectoryProperty getUiSourceDir();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    /** 允许直接引用原生控件的文件（相对包根 src/main/java/com/dhhxfggg/pjm 的路径）。 */
    private static final Set<String> ALLOWED_RELATIVE_PATHS =
        Set.of(
            "ui/component/PjmButtons.kt",
            "ui/component/PjmChip.kt",
            "ui/component/PjmCheckbox.kt",
            "ui/component/PjmDivider.kt",
            "ui/component/PjmProgress.kt",
            "ui/component/PagerArrowButton.kt",
            "ui/component/PjmTextField.kt",
            "ui/component/PjmSwitch.kt",
            "ui/screen/SettingsComponents.kt",
            "ui/theme/ThemeShowcase.kt");

    /** 被守卫的组件 -> 应该改用什么。 */
    private static final Map<String, String> GUARDED = buildGuarded();

    private static Map<String, String> buildGuarded() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Button", "PrimaryActionButton / TonalActionButton / DangerActionButton");
        m.put("TextButton", "TextActionButton");
        m.put("OutlinedButton", "TonalActionButton（需要可见外形时）");
        m.put("FilledTonalButton", "TonalActionButton");
        m.put("FilterChip", "PjmChip");
        m.put("HorizontalDivider", "PjmDivider");
        m.put("LinearProgressIndicator", "PjmLinearProgress");
        m.put("CircularProgressIndicator", "PjmCircularProgress");
        m.put("IconButton", "PjmIconButton");
        m.put("Checkbox", "PjmCheckbox");
        m.put("OutlinedTextField", "PjmTextField");
        m.put("Switch", "SettingsSwitch");
        return m;
    }

    private static String stripLineComment(String trimmed) {
        int idx = trimmed.indexOf("//");
        return (idx >= 0 ? trimmed.substring(0, idx) : trimmed).trim();
    }

    @TaskAction
    public void check() throws IOException {
        List<String> violations = new ArrayList<>();
        File root = getUiSourceDir().get().getAsFile();
        Path rootPath = root.toPath();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(rootPath)) {
            stream
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".kt"))
                .filter(p -> !ALLOWED_RELATIVE_PATHS.contains(rootPath.relativize(p).toString().replace(File.separatorChar, '/')))
                .forEach(files::add);
        }
        for (Path path : files) {
            Path rel = rootPath.relativize(path);
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            boolean wildcard = false;
            for (int index = 0; index < lines.size(); index++) {
                String trimmed = stripLineComment(lines.get(index).trim());
                if (!trimmed.startsWith("import ")) {
                    continue;
                }
                if (trimmed.startsWith("import androidx.compose.material3.*")) {
                    wildcard = true;
                    continue;
                }
                for (Map.Entry<String, String> e : GUARDED.entrySet()) {
                    String component = e.getKey();
                    String replacement = e.getValue();
                    String base = "import androidx.compose.material3." + component;
                    if (trimmed.equals(base) || trimmed.startsWith(base + " as ")) {
                        violations.add(rel + ":" + (index + 1) + " 直接引用了 " + component + " —— 改用 " + replacement);
                    }
                }
            }
            for (int index = 0; index < lines.size(); index++) {
                String trimmed = lines.get(index).trim();
                if (trimmed.startsWith("import ") || trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) {
                    continue;
                }
                String code = stripLineComment(trimmed);
                for (Map.Entry<String, String> e : GUARDED.entrySet()) {
                    String component = e.getKey();
                    String replacement = e.getValue();
                    Pattern qualified =
                        Pattern.compile("androidx\\.compose\\.material3\\." + Pattern.quote(component) + "\\s*\\(");
                    if (qualified.matcher(code).find()) {
                        violations.add(rel + ":" + (index + 1) + " 直接使用了全限定名 " + component + " —— 改用 " + replacement);
                    }
                    if (!wildcard) {
                        continue;
                    }
                    Pattern simple =
                        Pattern.compile("(?<![\\w.])" + Pattern.quote(component) + "\\s*\\(");
                    if (simple.matcher(code).find()) {
                        violations.add(rel + ":" + (index + 1) + " 直接调用了 " + component + " —— 改用 " + replacement);
                    }
                }
            }
        }

        File report = getReportFile().get().getAsFile();
        File parent = report.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        if (violations.isEmpty()) {
            Files.writeString(report.toPath(), "OK: UI 代码未直接引用受守控件\n", StandardCharsets.UTF_8);
            getLogger().lifecycle("统一组件守卫：通过（0 处违规）");
        } else {
            Files.writeString(report.toPath(), String.join("\n", violations) + "\n", StandardCharsets.UTF_8);
            for (String v : violations) {
                getLogger().error("统一组件守卫：" + v);
            }
            throw new GradleException(
                "发现 " + violations.size() + " 处直接引用 Material 原生控件。\n"
                    + "统一组件的意义是「改一处就是改全部」，直连会绕过它。\n"
                    + "详见 " + report.getAbsolutePath());
        }
    }
}

