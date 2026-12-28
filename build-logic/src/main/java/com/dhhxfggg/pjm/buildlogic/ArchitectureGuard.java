package com.dhhxfggg.pjm.buildlogic;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 分层守卫：domain/data 不得反向依赖 UI 或 Application 入口；扫描 :app 与 :core:domain 两个源根。 */
public abstract class ArchitectureGuard extends DefaultTask {
    @InputFiles
    public abstract ConfigurableFileCollection getSourceRoots();

    @TaskAction
    public void check() throws IOException {
        String sep = File.separator;
        List<Pattern> forbidden =
            List.of(
                Pattern.compile("^import com\\.dhhxfggg\\.pjm\\.ui\\."),
                Pattern.compile("^import com\\.dhhxfggg\\.pjm\\.MainApplication\\b"),
                Pattern.compile("^import com\\.dhhxfggg\\.pjm\\.MainActivity\\b"));
        List<Pattern> coreForbidden =
            List.of(
                Pattern.compile("^import android\\."),
                Pattern.compile("^import androidx\\."));
        List<String> violations = new ArrayList<>();
        for (File root : getSourceRoots().getFiles()) {
            if (!root.isDirectory()) continue;
            Path rootPath = root.toPath();
            String rootLabel = root.getName();
            boolean pureJvmCore = root.getAbsolutePath().replace('\\', '/').contains("/core/domain/");
            try (Stream<Path> stream = Files.walk(rootPath)) {
                stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".kt"))
                    .filter(
                        p -> {
                            String s = p.toString();
                            return s.contains(sep + "domain" + sep) || s.contains(sep + "data" + sep);
                        })
                    .forEach(
                        p -> {
                            try {
                                List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                                for (int i = 0; i < lines.size(); i++) {
                                    String line = lines.get(i);
                                    boolean hit = forbidden.stream().anyMatch(r -> r.matcher(line).find());
                                    if (!hit && pureJvmCore) {
                                        hit = coreForbidden.stream().anyMatch(r -> r.matcher(line).find());
                                    }
                                    if (hit) {
                                        violations.add(rootLabel + "/" + rootPath.relativize(p) + ":" + (i + 1) + ": " + line.trim());
                                    }
                                }
                            } catch (IOException e) {
                                throw new RuntimeException(e);
                            }
                        });
            }
        }
        if (!violations.isEmpty()) {
            throw new GradleException(
                "分层守卫失败：domain/data 不得 import ui、MainApplication 或 MainActivity；:core:domain 不得 import Android/AndroidX。请通过接口/作用域所有者注入。\n"
                    + String.join("\n", violations));
        }
    }
}

