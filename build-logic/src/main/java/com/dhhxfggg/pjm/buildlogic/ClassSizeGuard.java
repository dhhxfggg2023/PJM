package com.dhhxfggg.pjm.buildlogic;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * 大类/文件行数棘轮（checkClassSizes）。
 *
 * <p>统计 src/main/java/**&#47;*.kt 的行数；超过阈值的新文件直接失败，
 * 基线 class-sizes-baseline.txt 内的文件只许减少不许增长。
 */
public abstract class ClassSizeGuard extends DefaultTask {
    @InputDirectory
    public abstract DirectoryProperty getSourceRoot();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    @Internal
    public abstract RegularFileProperty getBaselineFile();

    @Input
    public abstract Property<Boolean> getUpdateBaseline();

    @Input
    public abstract Property<Integer> getThreshold();

    private static final class Row {
        final String path;
        final int lines;

        Row(String path, int lines) {
            this.path = path;
            this.lines = lines;
        }
    }

    @TaskAction
    public void check() throws IOException {
        File root = getSourceRoot().get().getAsFile();
        Path rootPath = root.toPath();
        int limit = getThreshold().get();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(rootPath)) {
            stream
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".kt"))
                .forEach(files::add);
        }
        List<Row> rows = new ArrayList<>();
        for (Path path : files) {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            String rel = rootPath.relativize(path).toString().replace(File.separatorChar, '/');
            rows.add(new Row(rel, countLines(text)));
        }
        rows.sort(Comparator.comparingInt((Row r) -> r.lines).reversed().thenComparing(r -> r.path));
        List<Row> over = new ArrayList<>();
        for (Row r : rows) {
            if (r.lines > limit) over.add(r);
        }
        File baseline = getBaselineFile().getOrNull() != null ? getBaselineFile().getOrNull().getAsFile() : null;
        if (getUpdateBaseline().get()) {
            if (baseline == null) throw new IllegalStateException("updateBaseline 需要先配置 baselineFile");
            if (baseline.getParentFile() != null) baseline.getParentFile().mkdirs();
            Files.writeString(baseline.toPath(), baselineContent(over, limit), StandardCharsets.UTF_8);
            getLogger().lifecycle("类大小：基线已更新（阈值 " + limit + "，收录 " + over.size() + " 个文件，" + baseline.getAbsolutePath() + "）");
            return;
        }
        Map<String, Integer> baselineMap =
            (baseline != null && baseline.isFile()) ? readBaseline(Files.readString(baseline.toPath(), StandardCharsets.UTF_8)) : new LinkedHashMap<>();
        List<String> violations = new ArrayList<>();
        for (Row r : over) {
            Integer allowed = baselineMap.get(r.path);
            if (allowed == null) {
                violations.add(r.path + "：" + r.lines + " 行，超过阈值 " + limit + " 行，且不在基线中 —— 请拆成职责更小的文件/协作者");
            } else if (r.lines > allowed) {
                violations.add(r.path + "：" + r.lines + " 行，比基线 " + allowed + " 行多 " + (r.lines - allowed) + " 行 —— 大文件只许变小，新逻辑请拆到新文件");
            }
        }
        StringBuilder report = new StringBuilder();
        report.append("类大小账单（阈值 ").append(limit).append(" 行）\n");
        report.append("=".repeat(60)).append('\n');
        report.append("Kotlin 文件数=").append(rows.size())
            .append("  超过阈值=").append(over.size())
            .append("  基线条目=").append(baselineMap.size()).append("\n\n");
        for (Row r : over) {
            Integer allowed = baselineMap.get(r.path);
            String mark;
            if (allowed == null) {
                mark = "新增超限";
            } else if (r.lines > allowed) {
                mark = "超过基线 +" + (r.lines - allowed);
            } else {
                mark = "基线=" + allowed;
            }
            report.append(String.format(Locale.ROOT, "%-58s %4d 行  %s%n", r.path, r.lines, mark));
        }
        if (!baselineMap.isEmpty()) {
            report.append('\n').append("可收紧的基线条目：\n");
            for (Map.Entry<String, Integer> e : new TreeMap<>(baselineMap).entrySet()) {
                String path = e.getKey();
                int allowed = e.getValue();
                Row cur = null;
                for (Row r : rows) {
                    if (r.path.equals(path)) {
                        cur = r;
                        break;
                    }
                }
                if (cur == null) {
                    report.append("  ").append(path).append("：文件已不存在，可从基线移除\n");
                } else if (cur.lines <= limit) {
                    report.append("  ").append(path).append("：已降到阈值内（").append(cur.lines).append(" 行），可从基线移除\n");
                } else if (cur.lines < allowed) {
                    report.append("  ").append(path).append("：比基线少 ").append(allowed - cur.lines)
                        .append(" 行（").append(cur.lines).append(" < ").append(allowed).append("），可收紧\n");
                }
            }
        }
        File reportFile = getReportFile().get().getAsFile();
        if (reportFile.getParentFile() != null) reportFile.getParentFile().mkdirs();
        Files.writeString(reportFile.toPath(), report.toString(), StandardCharsets.UTF_8);
        getLogger().lifecycle("类大小：阈值=" + limit + " 超过阈值=" + over.size() + " 个文件，完整账单：" + reportFile.getAbsolutePath());
        for (int i = 0; i < Math.min(5, over.size()); i++) {
            Row r = over.get(i);
            getLogger().lifecycle("  最大：" + r.path + "（" + r.lines + " 行）");
        }
        if (!violations.isEmpty()) {
            int shown = 0;
            for (String v : violations) {
                if (shown < 20) {
                    getLogger().error("类大小守卫：" + v);
                    shown++;
                }
            }
            if (violations.size() > 20) {
                getLogger().error("类大小守卫：……另有 " + (violations.size() - 20) + " 处，详见报告");
            }
            throw new GradleException(
                "发现 " + violations.size() + " 处类大小回归。\n"
                    + "规则：超过 " + limit + " 行的新文件必须拆分；基线内的大文件只许缩小，不许增长。\n"
                    + "拆小后用 -PclassSizesUpdateBaseline=true 收紧基线并一起提交。\n"
                    + "完整账单：" + reportFile.getAbsolutePath());
        }
        getLogger().lifecycle("类大小：棘轮通过（阈值 " + limit + "，基线 " + baselineMap.size() + " 条）");
    }

    private static int countLines(String text) {
        if (text.isEmpty()) return 0;
        int newlines = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') newlines++;
        }
        return text.endsWith("\n") ? newlines : newlines + 1;
    }

    private static String baselineContent(List<Row> over, int limit) {
        StringBuilder b = new StringBuilder();
        b.append("# 大类/文件行数棘轮基线 —— 只许变小，不许变大。\n");
        b.append("#\n");
        b.append("# 由 :app:checkClassSizes -PclassSizesUpdateBaseline=true 生成。\n");
        b.append("# 阈值：单个 Kotlin 文件 ").append(limit).append(" 行（仅统计 app/src/main/java 下的生产源码）。\n");
        b.append("# 每行格式：相对 app/src/main/java 的路径=允许的最大行数。\n");
        b.append("# 新文件超过阈值会直接失败；基线内文件只许减少，拆小后请重新生成基线并提交。\n");
        b.append("# 不要为了让新增代码通过而调高这里的数字 —— 请拆到新文件/协作者。\n");
        for (Row r : over) {
            b.append(r.path).append('=').append(r.lines).append('\n');
        }
        return b.toString();
    }

    private static Map<String, Integer> readBaseline(String text) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int index = line.lastIndexOf('=');
            if (index <= 0) continue;
            String path = line.substring(0, index).trim();
            String linesText = line.substring(index + 1).trim();
            try {
                result.put(path, Integer.parseInt(linesText));
            } catch (NumberFormatException ignored) {
                // skip malformed
            }
        }
        return result;
    }
}

