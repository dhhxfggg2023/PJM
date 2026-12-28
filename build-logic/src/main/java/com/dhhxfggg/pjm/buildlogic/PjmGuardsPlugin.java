package com.dhhxfggg.pjm.buildlogic;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/**
 * 把五个源码守卫任务注册到宿主模块（当前为 :app），任务路径保持不变：
 * :app:checkArchitecture / :app:checkClassSizes / :app:checkUnifiedComponents /
 * :app:checkSourceEncoding / :app:checkDesignTokens。
 *
 * <p>扫描目录与基线的相对路径都是 :app 工程目录内的约定（src/main/java、
 * class-sizes-baseline.txt、design-tokens-baseline.txt），因此插件只负责接线，
 * 任务实现全部位于 build-logic/src/main/java。
 */
public class PjmGuardsPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        project
            .getTasks()
            .register("checkArchitecture", ArchitectureGuard.class, task -> {
                task.setGroup("verification");
                task.setDescription("守卫：domain/data 不得反向依赖 UI 或 Application 入口（含 :core:domain）");
                task.getSourceRoots().from(
                    project.file("src/main/java"),
                    project.getRootProject().file("core/domain/src/main/kotlin"));
            });

        project
            .getTasks()
            .register("checkUnifiedComponents", UnifiedComponentGuard.class, task -> {
                task.setGroup("verification");
                task.setDescription("守卫：UI 代码不得直接引用受统一组件管理的 Material 控件（E5）");
                // 扫描整个包根而不是只扫 ui/：MainActivity 在包根下，它里面也有裸 Button / OutlinedButton。
                task.getUiSourceDir().set(project.getLayout().getProjectDirectory().dir("src/main/java/com/dhhxfggg/pjm"));
                task.getReportFile().set(project.getLayout().getBuildDirectory().file("reports/unified-components.txt"));
            });

        project
            .getTasks()
            .register("checkSourceEncoding", SourceEncodingGuard.class, task -> {
                task.setGroup("verification");
                task.setDescription("守卫：app 主源/单测/androidTest、:core:domain 与 build-logic 源文件必须是合法 UTF-8，且不得含编码损坏残留字符");
                task.getSourceRoots().from(
                    project.file("src/main"),
                    project.file("src/test"),
                    project.file("src/androidTest"),
                    project.getRootProject().file("core/domain/src"),
                    project.getRootProject().file("build-logic/src"));
                task.getReportFile().set(project.getLayout().getBuildDirectory().file("reports/source-encoding.txt"));
            });

        project
            .getTasks()
            .register("checkDesignTokens", DesignTokenGuard.class, task -> {
                task.setGroup("verification");
                task.setDescription("设计令牌棘轮：裸 dp 不得比 design-tokens-baseline.txt 更多");
                task.getUiSourceDir().set(project.getLayout().getProjectDirectory().dir("src/main/java/com/dhhxfggg/pjm/ui"));
                task.getReportFile().set(project.getLayout().getBuildDirectory().file("reports/design-tokens.txt"));
                // 基线跟着源码走：它是契约，不是构建产物。
                task.getBaselineFile().set(project.getLayout().getProjectDirectory().file("design-tokens-baseline.txt"));
                // 一律重跑：这个任务只走一遍源码树，一秒不到。
                task.getOutputs().upToDateWhen(t -> false);
                task.getUpdateBaseline()
                    .set(
                        project
                            .getProviders()
                            .gradleProperty("designTokensUpdateBaseline")
                            .map(s -> Boolean.parseBoolean(s))
                            .orElse(false));
                task.getBlocking()
                    .set(
                        project
                            .getProviders()
                            .gradleProperty("designTokensBlocking")
                            .map(s -> Boolean.parseBoolean(s))
                            .orElse(false));
            });

        project
            .getTasks()
            .register("checkClassSizes", ClassSizeGuard.class, task -> {
                task.setGroup("verification");
                task.setDescription("大类守卫：已有大文件只许缩小，新文件不得超过 500 行");
                task.getSourceRoot().set(project.getLayout().getProjectDirectory().dir("src/main/java"));
                task.getReportFile().set(project.getLayout().getBuildDirectory().file("reports/class-sizes.txt"));
                task.getBaselineFile().set(project.getLayout().getProjectDirectory().file("class-sizes-baseline.txt"));
                task.getThreshold().set(500);
                task.getOutputs().upToDateWhen(t -> false);
                task.getUpdateBaseline()
                    .set(
                        project
                            .getProviders()
                            .gradleProperty("classSizesUpdateBaseline")
                            .map(s -> Boolean.parseBoolean(s))
                            .orElse(false));
            });
    }
}

