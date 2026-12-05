package com.example.freeze.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledApp(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val enabled: Boolean
)

data class ListenerComponent(
    val packageName: String,
    val className: String,
    val label: String
) {
    val flattened: String get() = "$packageName/$className"
}

/**
 * 已安装应用与通知监听组件查询。全部走 PackageManager 公开 API。
 */
class AppCatalog(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager

    suspend fun installedApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS
        pm.getInstalledApplications(flags)
            .asSequence()
            .filter { it.packageName != context.packageName }
            .map { info ->
                val system = (info.flags and (
                    android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                        android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                    )) != 0
                InstalledApp(
                    packageName = info.packageName,
                    label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName),
                    isSystem = system,
                    enabled = info.enabled
                )
            }
            .sortedWith(compareByDescending<InstalledApp> { it.label.lowercase() }.reversed())
            .toList()
    }

    suspend fun isSystemApp(packageName: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            (info.flags and (
                android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                    android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                )) != 0
        }.getOrDefault(false)
    }

    /**
     * 查询某包内的 NotificationListenerService 组件。
     *
     * 判定依据是 service 声明了 android.permission.BIND_NOTIFICATION_LISTENER_SERVICE
     * （系统授予通知监听权限后绑定的就是这类服务），比按类名猜更可靠。
     * 若查不到，调用方必须明确提示"该应用未声明通知监听服务"，不能静默成功。
     */
    suspend fun listenerComponents(packageName: String): List<ListenerComponent> =
        withContext(Dispatchers.IO) {
            val fromServices = runCatching {
                val info = pm.getPackageInfo(
                    packageName,
                    PackageManager.GET_SERVICES or PackageManager.MATCH_DISABLED_COMPONENTS
                )
                info.services.orEmpty()
                    .filter { it.permission == NotificationListenerService.SERVICE_INTERFACE }
                    .map { serviceInfo ->
                        ListenerComponent(
                            packageName = packageName,
                            className = serviceInfo.name,
                            label = runCatching {
                                serviceInfo.loadLabel(pm).toString()
                            }.getOrDefault(serviceInfo.name)
                        )
                    }
            }.getOrDefault(emptyList())

            if (fromServices.isNotEmpty()) {
                fromServices.distinctBy { it.className }
            } else {
                // 兜底：部分应用的监听服务未声明 permission，但可被系统 intent 查询到。
                runCatching {
                    val intent = Intent(NotificationListenerService.SERVICE_INTERFACE).setPackage(packageName)
                    pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
                        .orEmpty()
                        .filter { it.serviceInfo.packageName == packageName }
                        .map { resolve ->
                            ListenerComponent(
                                packageName = packageName,
                                className = resolve.serviceInfo.name,
                                label = runCatching {
                                    resolve.serviceInfo.loadLabel(pm).toString()
                                }.getOrDefault(resolve.serviceInfo.name)
                            )
                        }
                        .distinctBy { it.className }
                }.getOrDefault(emptyList())
            }
        }
}
