package com.dhhxfggg.pjm.buildlogic;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 源文件编码守卫：扫描 app 主源/单测/androidTest、:core:domain 与 build-logic 的全部文本源码，
 * 源文件必须是合法 UTF-8，不得含编码损坏残留字符（U+FFFD、私用区、欧元符号），
 * 且同一文件不得混用 CRLF/LF 行尾。
 */
public abstract class SourceEncodingGuard extends DefaultTask {
    @InputFiles
    public abstract ConfigurableFileCollection getSourceRoots();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    @TaskAction
    public void check() throws IOException {
        List<String> violations = new ArrayList<>();
        Set<String> extensions = Set.of("kt", "kts", "xml", "java");
        for (File root : getSourceRoots().getFiles()) {
            if (!root.isDirectory()) continue;
            Path rootPath = root.toPath();
            List<Path> files = new ArrayList<>();
            try (Stream<Path> stream = Files.walk(rootPath)) {
                stream
                    .filter(Files::isRegularFile)
                    .filter(
                        p -> {
                            String name = p.getFileName().toString();
                            int dot = name.lastIndexOf('.');
                            return dot > 0 && extensions.contains(name.substring(dot + 1));
                        })
                    .forEach(files::add);
            }
            for (Path path : files) {
                String rel = rootPath.relativize(path).toString();
                String text;
                try {
                    CharsetDecoder strictDecoder =
                        StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT);
                    text = strictDecoder.decode(ByteBuffer.wrap(Files.readAllBytes(path))).toString();
                } catch (Exception e) {
                    violations.add(root.getName() + "/" + rel + " 不是合法的 UTF-8（" + e.getClass().getSimpleName() + "）—— 文件编码已被破坏");
                    continue;
                }
                String where = root.getName() + "/" + rel;
                String body = text.startsWith("\uFEFF") ? text.substring(1) : text;
                int crlfCount = 0;
                for (int i = 0; i < body.length(); i++) {
                    if (body.charAt(i) == '\r') crlfCount++;
                }
                int lfCount = 0;
                for (int i = 0; i < body.length(); i++) {
                    if (body.charAt(i) == '\n') lfCount++;
                }
                lfCount -= crlfCount;
                if (crlfCount > 0 && lfCount > 0) {
                    violations.add(where + " 行尾混用（CRLF " + crlfCount + " 行 / LF " + lfCount + " 行）—— 一个文件只能有一种行尾");
                }
                String[] lines = body.split("\n", -1);
                for (int index = 0; index < lines.length; index++) {
                    int lineNo = index + 1;
                    String line = lines[index].endsWith("\r") ? lines[index].substring(0, lines[index].length() - 1) : lines[index];
                    for (int col = 0; col < line.length(); col++) {
                        int code = line.charAt(col);
                        String reason = null;
                        if (code == 0xFFFD) {
                            reason = "替换字符 U+FFFD";
                        } else if (code >= 0xE000 && code <= 0xF8FF) {
                            reason = String.format("私用区字符 U+%04X", code);
                        } else if (code == 0x20AC) {
                            reason = "欧元符号 U+20AC";
                        }
                        if (reason != null) {
                            violations.add(where + ":" + lineNo + ":" + col + " 出现" + reason + " —— 该文件的中文曾被按错编码处理，需按正常 UTF-8 重新写");
                        }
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
            Files.writeString(report.toPath(), "OK: 源文件编码正常，无无法还原的字符\n", StandardCharsets.UTF_8);
            getLogger().lifecycle("编码守卫：通过（0 处）");
        } else {
            Files.writeString(report.toPath(), String.join("\n", violations) + "\n", StandardCharsets.UTF_8);
            int shown = 0;
            for (String v : violations) {
                if (shown < 20) {
                    getLogger().error("编码守卫：" + v);
                    shown++;
                }
            }
            if (violations.size() > 20) {
                getLogger().error("编码守卫：……另有 " + (violations.size() - 20) + " 处，详见报告");
            }
            throw new GradleException(
                "发现 " + violations.size() + " 处编码损坏。\n"
                    + "这类字符能通过编译，却会让工具链按字符偏移定位时算错（lint 曾因此越界崩溃）。\n"
                    + "修法：用 UTF-8 正常重写受影响的行，不要用 shell 命令或文本 cmdlet 中转中文。\n"
                    + "详见 " + report.getAbsolutePath());
        }
    }
}

