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
 * <p>白名单：统一组件自身与设计对照页 ThemeShowcase 豁免。
 */
public abstract class UnifiedComponentGuard extends DefaultTask {
    @InputDirectory
    public abstract DirectoryProperty getUiSourceDir();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    /** 允许直接引用原生控件的文件（统一组件自身 + 设计对照页）。 */
    private static final Set<String> ALLOWED_FILES =
        Set.of(
            "PjmButtons.kt",
            "PjmChip.kt",
            "PjmCheckbox.kt",
            "PjmDivider.kt",
            "PjmProgress.kt",
            "PagerArrowButton.kt",
            "PjmTextField.kt",
            "PjmSwitch.kt",
            "SettingsComponents.kt",
            "ThemeShowcase.kt");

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
                .filter(p -> !ALLOWED_FILES.contains(p.getFileName().toString()))
                .forEach(files::add);
        }
        for (Path path : files) {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            boolean wildcard = false;
            for (int index = 0; index < lines.size(); index++) {
                String trimmed = lines.get(index).trim();
                if (!trimmed.startsWith("import ")) {
                    continue;
                }
                if (trimmed.equals("import androidx.compose.material3.*")) {
                    wildcard = true;
                    continue;
                }
                for (Map.Entry<String, String> e : GUARDED.entrySet()) {
                    String component = e.getKey();
                    String replacement = e.getValue();
                    if (trimmed.equals("import androidx.compose.material3." + component)) {
                        Path rel = rootPath.relativize(path);
                        violations.add(rel + ":" + (index + 1) + " 直接引用了 " + component + " —— 改用 " + replacement);
                    }
                }
            }
            if (!wildcard) {
                continue;
            }
            Path rel = rootPath.relativize(path);
            for (int index = 0; index < lines.size(); index++) {
                String trimmed = lines.get(index).trim();
                if (trimmed.startsWith("import ") || trimmed.startsWith("*") || trimmed.startsWith("//")) {
                    continue;
                }
                String code = trimmed.contains("//") ? trimmed.substring(0, trimmed.indexOf("//")) : trimmed;
                for (Map.Entry<String, String> e : GUARDED.entrySet()) {
                    String component = e.getKey();
                    String replacement = e.getValue();
                    Pattern pattern =
                        Pattern.compile("(?<![\\w.])" + Pattern.quote(component) + "\\s*\\(");
                    if (pattern.matcher(code).find()) {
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

