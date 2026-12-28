package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.sandbox.SandboxCredentialStore
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.MigrationFlags
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * 「恢复出厂设置」保护凭据与一次性迁移完成标志的回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsResetSafetyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val background = Executors.newCachedThreadPool()
    private val tempDataStoreDirs = mutableListOf<File>()
    private val storeJobs = mutableListOf<Job>()
    private val touchedPrefs = mutableSetOf<String>()

    @After
    fun tearDown() {
        background.shutdownNow()
        storeJobs.forEach { it.cancel() }
        touchedPrefs.forEach { name ->
            context
                .getSharedPreferences(name, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
        touchedPrefs.clear()
        tempDataStoreDirs.forEach { it.deleteRecursively() }
        tempDataStoreDirs.clear()
    }

    @Test
    fun resetAllSettings_preservesCredentialsAndMigrationFlag_clearsNormalSettings() {
        val (manager, store) = newManager()
        val credentialPrefs = credentialPrefNames()
        credentialPrefs.forEachIndexed { index, name ->
            openPrefs(name).edit().putString("sentinel", "credential-$index").commit()
        }
        MigrationFlags.markTextsCategoryMigrated(context)
        openPrefs(MigrationFlags.PREFS_FILE_NAME)
            .edit()
            .putString("ordinary_misc", "to-be-cleared")
            .commit()
        openPrefs("pjm_audio").edit().putString("ordinary_audio", "to-be-cleared").commit()
        assertOnDisk(credentialPrefs + listOf(MigrationFlags.PREFS_FILE_NAME, "pjm_audio"))
        assertTrue(MigrationFlags.isTextsCategoryMigrated(context))

        val ordinaryDsKey = stringPreferencesKey("ordinary_ds_key")
        runBlocking {
            manager.updateMigrationDone(true)
            manager.setPjmNamingMigrationDone(true)
            store.edit { it[ordinaryDsKey] = "to-be-cleared" }
        }

        runReset(manager)

        credentialPrefs.forEachIndexed { index, name ->
            assertEquals("$name 的凭据不能被恢复出厂设置清除", "credential-$index", openPrefs(name).getString("sentinel", null))
        }
        val misc = openPrefs(MigrationFlags.PREFS_FILE_NAME)
        assertTrue("文本分类迁移完成标志不能被重置", MigrationFlags.isTextsCategoryMigrated(context))
        assertTrue(
            "兼容旧代码直接按键名读取",
            misc.getBoolean(MigrationFlags.KEY_TEXTS_CATEGORY_MIGRATED, false),
        )
        assertNull("普通 misc 设置项应被清除", misc.getString("ordinary_misc", null))
        assertNull("其他非凭据 SP 设置项应被清除", openPrefs("pjm_audio").getString("ordinary_audio", null))
        runBlocking {
            assertNull("普通 DataStore 设置项应被清除", store.data.first()[ordinaryDsKey])
            assertTrue("DataStore 迁移完成标志应保留", store.data.first()[SettingsManager.KEY_MIGRATION_DONE] == true)
            assertTrue("命名迁移 v2 标志应保留", manager.isPjmNamingMigrationDone())
        }
    }

    @Test
    fun resetAllSettings_doesNotMarkTextsCategoryMigratedWhenNotDone() {
        val (manager, _) = newManager()
        val credentialPrefs = credentialPrefNames()
        credentialPrefs.forEach { name -> openPrefs(name).edit().putString("s", "v").commit() }
        openPrefs(MigrationFlags.PREFS_FILE_NAME)
            .edit()
            .putBoolean(MigrationFlags.KEY_TEXTS_CATEGORY_MIGRATED, false)
            .putString("junk", "1")
            .commit()
        assertOnDisk(credentialPrefs + MigrationFlags.PREFS_FILE_NAME)

        runReset(manager)

        val misc = openPrefs(MigrationFlags.PREFS_FILE_NAME)
        assertFalse(MigrationFlags.isTextsCategoryMigrated(context))
        assertFalse(misc.contains(MigrationFlags.KEY_TEXTS_CATEGORY_MIGRATED))
        assertNull(misc.getString("junk", null))
        credentialPrefs.forEach { name -> assertEquals("v", openPrefs(name).getString("s", null)) }
    }

    @Test
    fun ownerConstants_keepLegacyFileAndKeyNames() {
        assertEquals("ai_credential_store", AiCredentialStore.PREFS_FILE_NAME)
        assertEquals("archive_password_store", ArchivePasswordStore.PREFS_FILE_NAME)
        assertEquals("pjm_plugin_secrets", PjmPluginSecureStore.PREFS_FILE_NAME)
        assertEquals("sandbox_credentials", SandboxCredentialStore.PREFS_FILE_NAME)
        assertEquals("pjm_misc_prefs", MigrationFlags.PREFS_FILE_NAME)
        assertEquals("texts_category_migrated", MigrationFlags.KEY_TEXTS_CATEGORY_MIGRATED)
    }

    private fun credentialPrefNames(): List<String> =
        listOf(
            AiCredentialStore.PREFS_FILE_NAME,
            ArchivePasswordStore.PREFS_FILE_NAME,
            PjmPluginSecureStore.PREFS_FILE_NAME,
            SandboxCredentialStore.PREFS_FILE_NAME,
        )

    private fun openPrefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE).also { touchedPrefs += name }

    private fun assertOnDisk(names: List<String>) {
        val dir = File(context.applicationInfo.dataDir, "shared_prefs")
        names.forEach { name -> assertTrue("$name.xml 应已落盘", File(dir, "$name.xml").isFile) }
    }

    private fun newManager(): Pair<SettingsManager, DataStore<Preferences>> {
        val dir = Files.createTempDirectory("pjm-reset-safety-test").toFile()
        tempDataStoreDirs += dir
        val job = SupervisorJob()
        storeJobs += job
        val store =
            PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                File(dir, "app_settings.preferences_pb")
            }
        return SettingsManager(context).apply { useDataStoreForTest(store) } to store
    }

    /** Robolectric 主 Looper 为 PAUSED：挂起写放在后台线程，主线程只 sleep 轮询，不 idle。 */
    private fun runReset(manager: SettingsManager) {
        val failure = AtomicReference<Throwable?>()
        val done = AtomicReference<Boolean>()
        background.submit {
            runCatching { runBlocking { manager.resetAllSettings() } }
                .onFailure { failure.set(it) }
            done.set(true)
        }
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline && done.get() != true) {
            Thread.sleep(20)
        }
        assertNull("resetAllSettings 不应抛异常", failure.get())
        assertTrue("resetAllSettings 应在超时前完成", done.get() == true)
    }
}
