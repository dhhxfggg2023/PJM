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
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 设计令牌守卫：棘轮（ratchet）。
 *
 * <p>基线在 design-tokens-baseline.txt，裸 dp 总数只许下降不许上升。
 */
public abstract class DesignTokenGuard extends DefaultTask {
    @InputDirectory
    public abstract DirectoryProperty getUiSourceDir();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    @Input
    public abstract Property<Boolean> getBlocking();

    @Internal
    public abstract RegularFileProperty getBaselineFile();

    @Input
    public abstract Property<Boolean> getUpdateBaseline();

    /** 令牌引用：出现任意一个就算这个文件接入了令牌体系。 */
    private static final Pattern TOKEN_USE =
        Pattern.compile("PjmSpacing\\.|AppShapes\\.|PjmIconSize\\.|PjmStroke\\.|PjmMotion\\.|PjmTouchTarget\\.");

    /** 裸 dp 字面量。 */
    private static final Pattern RAW_DP = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\.dp\\b");

    /** 内容约束：这些 modifier 里的 dp 是设计意图，不要求令牌化。 */
    private static final Pattern CONTENT_CONSTRAINT =
        Pattern.compile("(widthIn|heightIn|requiredWidth|requiredHeight|defaultMinSize)\\s*\\(");

    /** 令牌定义文件自身：相对 UI 根路径，定义裸 dp 是它们的职责，不计入裸 dp 账单。 */
    private static final java.util.Set<String> TOKEN_DEFINITION_FILES =
        java.util.Set.of("theme/PjmSpacing.kt", "theme/PjmMotion.kt");

    private static final class Row {
        final String file;
        final int dp;
        final int tokens;
        final int lines;

        Row(String file, int dp, int tokens, int lines) {
            this.file = file;
            this.dp = dp;
            this.tokens = tokens;
            this.lines = lines;
        }
    }

    @TaskAction
    public void scan() throws IOException {
        File root = getUiSourceDir().get().getAsFile();
        Path rootPath = root.toPath();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(rootPath)) {
            stream
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".kt"))
                .filter(p -> !TOKEN_DEFINITION_FILES.contains(rootPath.relativize(p).toString().replace(File.separatorChar, '/')))
                .forEach(files::add);
        }
        List<Row> rows = new ArrayList<>();
        for (Path path : files) {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            int dp = 0;
            for (String line : text.split("\n", -1)) {
                if (!CONTENT_CONSTRAINT.matcher(line).find()) {
                    Matcher m = RAW_DP.matcher(line);
                    while (m.find()) dp++;
                }
            }
            int tokens = 0;
            Matcher tm = TOKEN_USE.matcher(text);
            while (tm.find()) tokens++;
            int lines = 0;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') lines++;
            }
            lines += 1;
            rows.add(new Row(rootPath.relativize(path).toString().replace(File.separatorChar, '/'), dp, tokens, lines));
        }
        rows.sort(Comparator.comparingInt((Row r) -> r.dp).reversed().thenComparing(r -> r.file));

        int totalDp = 0;
        int totalTokens = 0;
        int untouched = 0;
        for (Row r : rows) {
            totalDp += r.dp;
            totalTokens += r.tokens;
            if (r.dp > 0 && r.tokens == 0) untouched++;
        }

        StringBuilder report = new StringBuilder();
        report.append("设计令牌账单（裸 dp 字面量 / 令牌引用）").append('\n');
        report.append("=".repeat(60)).append('\n');
        report.append("文件数=").append(rows.size())
            .append("  裸dp=").append(totalDp)
            .append("  令牌引用=").append(totalTokens)
            .append("  一处令牌都没用的文件=").append(untouched).append('\n');
        report.append('\n');
        for (Row r : rows) {
            if (r.dp > 0) {
                report.append(String.format(Locale.ROOT, "%-48s dp=%-4d 令牌=%-4d 行=%d%n", r.file, r.dp, r.tokens, r.lines));
            }
        }

        File reportFile = getReportFile().get().getAsFile();
        File parent = reportFile.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.writeString(reportFile.toPath(), report.toString(), StandardCharsets.UTF_8);

        getLogger().lifecycle("设计令牌：裸dp=" + totalDp + " 令牌引用=" + totalTokens + " 未接入文件=" + untouched);
        for (int i = 0; i < Math.min(5, rows.size()); i++) {
            Row r = rows.get(i);
            getLogger().lifecycle("  偏移最大：" + r.file + "（dp=" + r.dp + " 令牌=" + r.tokens + "）");
        }
        getLogger().lifecycle("完整账单：" + reportFile.getAbsolutePath());

        File baseline = getBaselineFile().getOrNull() != null ? getBaselineFile().getOrNull().getAsFile() : null;
        if (getUpdateBaseline().get()) {
            if (baseline == null) {
                throw new IllegalStateException("updateBaseline 需要先配置 baselineFile");
            }
            File target = baseline;
            if (target.getParentFile() != null) target.getParentFile().mkdirs();
            Files.writeString(target.toPath(), baselineContent(totalDp, totalTokens), StandardCharsets.UTF_8);
            getLogger().lifecycle("设计令牌：基线已更新为 裸dp=" + totalDp + " 令牌引用=" + totalTokens + "（" + target.getAbsolutePath() + "）");
            return;
        }

        if (baseline == null || !baseline.isFile()) {
            getLogger().lifecycle("设计令牌：还没有基线（" + (baseline != null ? baseline.getAbsolutePath() : "未配置") + "），本次只记账不拦截。");
            getLogger().lifecycle("设计令牌：用 -PdesignTokensUpdateBaseline=true 生成基线后开始棘轮。");
            return;
        }

        int[] base = readBaseline(Files.readString(baseline.toPath(), StandardCharsets.UTF_8));
        int baselineDp = base[0];
        if (totalDp > baselineDp) {
            StringBuilder top = new StringBuilder();
            for (int i = 0; i < Math.min(5, rows.size()); i++) {
                Row r = rows.get(i);
                if (i > 0) top.append('\n');
                top.append("  ").append(r.file).append("：dp=").append(r.dp);
            }
            throw new GradleException(
                "裸 dp 比基线多了 " + (totalDp - baselineDp) + " 处（" + baselineDp + " → " + totalDp + "）。\n"
                    + "新增的间距/圆角/图标尺寸请用 PjmSpacing、AppShapes、PjmIconSize、PjmStroke。\n"
                    + "最需要处理的文件：\n" + top + "\n"
                    + "完整账单：" + reportFile.getAbsolutePath() + "\n"
                    + "确实无法避免时（例如一次性新页面），迁移掉等量的旧裸 dp 后再提交；\n"
                    + "调低基线用 -PdesignTokensUpdateBaseline=true。");
        }
        if (totalDp < baselineDp) {
            getLogger().lifecycle(
                "设计令牌：比基线少了 " + (baselineDp - totalDp) + " 处（" + baselineDp + " → " + totalDp + "）。"
                    + "用 -PdesignTokensUpdateBaseline=true 把基线降下来，从此不许回升。");
        }
        getLogger().lifecycle("设计令牌：棘轮通过（基线 " + baselineDp + "，当前 " + totalDp + "）");

        if (getBlocking().get() && untouched > 0) {
            throw new GradleException(
                "还有 " + untouched + " 个 UI 文件一处令牌都没用（详见 " + reportFile.getAbsolutePath() + "）。\n"
                    + "把间距/圆角/图标尺寸换成 PjmSpacing、AppShapes、PjmIconSize、PjmStroke 后再打开这个闸门。");
        }
    }

    private static String baselineContent(int rawDp, int tokens) {
        return "# 设计令牌棘轮基线 —— 裸 dp 只许变少，不许变多。\n"
            + "#\n"
            + "# 由 :app:checkDesignTokens -PdesignTokensUpdateBaseline=true 生成。\n"
            + "# 迁移掉一部分裸间距之后再跑一次，把这两个数字降下来并一起提交。\n"
            + "# 数字变大等于「这一批新增了裸间距」—— 请改代码，不要改这个文件。\n"
            + "rawDp=" + rawDp + "\n"
            + "tokenRefs=" + tokens + "\n";
    }

    private static int[] readBaseline(String text) {
        int rawDp = 0;
        int tokens = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("rawDp=")) {
                try {
                    rawDp = Integer.parseInt(line.substring("rawDp=".length()).trim());
                } catch (NumberFormatException ignored) {
                    rawDp = 0;
                }
            } else if (line.startsWith("tokenRefs=")) {
                try {
                    tokens = Integer.parseInt(line.substring("tokenRefs=".length()).trim());
                } catch (NumberFormatException ignored) {
                    tokens = 0;
                }
            }
        }
        return new int[] {rawDp, tokens};
    }
}

