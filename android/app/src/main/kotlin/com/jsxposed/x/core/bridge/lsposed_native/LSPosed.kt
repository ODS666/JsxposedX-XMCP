package com.jsxposed.x.core.bridge.lsposed_native

import android.content.Context
import android.os.ParcelFileDescriptor
import com.jsxposed.x.core.bridge.xposed_js_snapshot.XposedScriptSnapshotRepository
import com.jsxposed.x.core.utils.log.LogX
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/**
 * LSPosed 服务桥（加固版）
 *
 * 相对上游 6.1.1 的改动（全部向后兼容）：
 *  1) requestScope 暴露完整回调（prompted/approved/denied/timeout/failed）——上游只实现 3 个，
 *     缺 onScopeRequestPrompted / onScopeRequestTimeout，正是「申请了但看起来啥也没发生」的盲区。
 *  2) 新增 listScope()：作用域是判断注入可能性的前提，读失败不能静默返回空。
 *  3) 新增 apiVersion()：用于识别「模块 API 102 装在只支持 101 的框架上」这类静默跳过。
 *  4) 新增 removeScopeWithError()：上游把错误吞成 false，排查时拿不到原因。
 */
class LSPosed(private val context: Context) {

    /** requestScope 的完整回调面，供 McpExtras 做同步等待 + 精确定位失败原因。 */
    interface ScopeCallback {
        fun onPrompted(packageName: String) {}
        fun onApproved(packageName: String) {}
        fun onDenied(packageName: String) {}
        fun onTimeout(packageName: String) {}
        fun onFailed(packageName: String, message: String) {}
    }

    companion object {
        private const val TAG = "LSPosed"

        @Volatile
        private var xposedService: XposedService? = null

        @Volatile
        private var listenerRegistered = false

        @Synchronized
        fun initService(context: Context) {
            if (listenerRegistered) return

            try {
                XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                    override fun onServiceBind(service: XposedService) {
                        xposedService = service
                        LogX.d(TAG, "XposedService connected, API=${runCatching { service.getAPIVersion() }.getOrNull()}")
                        migrateLocalToRemote(context, service)
                        XposedScriptSnapshotRepository(context).rebuildAllSnapshots()
                    }

                    override fun onServiceDied(service: XposedService) {
                        xposedService = null
                        LogX.w(TAG, "XposedService disconnected")
                    }
                })
                listenerRegistered = true
            } catch (e: Exception) {
                listenerRegistered = false
                LogX.e(TAG, "registerListener failed: ${e.message}")
            }
        }

        private fun migrateLocalToRemote(context: Context, service: XposedService) {
            try {
                val local = context.getSharedPreferences("pinia", Context.MODE_PRIVATE)
                val localMap = local.all
                if (localMap.isEmpty()) return

                val remote = service.getRemotePreferences("pinia")
                val editor = remote.edit()
                for ((key, value) in localMap) {
                    when (value) {
                        is String -> editor.putString(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is Int -> editor.putInt(key, value)
                        is Float -> editor.putFloat(key, value)
                        is Long -> editor.putLong(key, value)
                        else -> {}
                    }
                }
                editor.apply()
                LogX.d(TAG, "Migrated local pinia data to RemotePreferences, size=${localMap.size}")
            } catch (e: Exception) {
                LogX.e(TAG, "migrateLocalToRemote failed: ${e.message}")
            }
        }

        fun isServiceConnected(): Boolean = xposedService != null

        /** 框架 API 版本；未连接返回 -1。用于识别模块/框架 API 错配。 */
        fun apiVersion(): Int = try {
            xposedService?.getAPIVersion() ?: -1
        } catch (e: Exception) {
            LogX.e(TAG, "getAPIVersion failed: ${e.message}")
            -1
        }

        fun getRemotePreferences(group: String): android.content.SharedPreferences? {
            return try {
                xposedService?.getRemotePreferences(group)
            } catch (e: Exception) {
                LogX.e(TAG, "getRemotePreferences failed: ${e.message}")
                null
            }
        }

        fun listRemoteFiles(): List<String> {
            return try {
                xposedService?.listRemoteFiles()?.toList() ?: emptyList()
            } catch (e: UnsupportedOperationException) {
                LogX.e(TAG, "listRemoteFiles unsupported: ${e.message}")
                emptyList()
            } catch (e: Exception) {
                LogX.e(TAG, "listRemoteFiles failed: ${e.message}")
                emptyList()
            }
        }

        fun openRemoteFile(name: String): ParcelFileDescriptor? {
            return try {
                xposedService?.openRemoteFile(name)
            } catch (e: UnsupportedOperationException) {
                LogX.e(TAG, "openRemoteFile unsupported: name=$name error=${e.message}")
                null
            } catch (e: Exception) {
                LogX.e(TAG, "openRemoteFile failed: name=$name error=${e.message}")
                null
            }
        }

        /** 当前作用域快照。未连接时返回空表，调用方需同时看 isServiceConnected()。 */
        fun listScope(): List<String> = try {
            xposedService?.getScope()?.toList() ?: emptyList()
        } catch (e: Exception) {
            LogX.e(TAG, "getScope failed: ${e.message}")
            emptyList()
        }

        /** 发起作用域申请，回调全部转发给 [cb]。不吞异常，失败原因原样回传。 */
        fun requestScope(packageName: String, cb: ScopeCallback) {
            val service = xposedService ?: run {
                cb.onFailed(packageName, "XposedService 未连接")
                return
            }
            try {
                service.requestScope(packageName, object : XposedService.OnScopeEventListener {
                    override fun onScopeRequestPrompted(packageName: String) =
                        cb.onPrompted(packageName)

                    override fun onScopeRequestApproved(packageName: String) =
                        cb.onApproved(packageName)

                    override fun onScopeRequestDenied(packageName: String) =
                        cb.onDenied(packageName)

                    override fun onScopeRequestTimeout(packageName: String) =
                        cb.onTimeout(packageName)

                    override fun onScopeRequestFailed(packageName: String, message: String) =
                        cb.onFailed(packageName, message)
                })
            } catch (e: Exception) {
                LogX.e(TAG, "requestScope throw: ${e.message}")
                cb.onFailed(packageName, e.message ?: e.javaClass.simpleName)
            }
        }

        /** 移除作用域；成功返回 null，失败返回原因（上游只给 Boolean）。 */
        fun removeScopeWithError(packageName: String): String? {
            val service = xposedService ?: return "XposedService 未连接"
            return try {
                service.removeScope(packageName)
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
        }
    }

    fun addScope(packageName: String): Boolean {
        val service = xposedService ?: run {
            LogX.w(TAG, "XposedService not connected, cannot add scope: $packageName")
            return false
        }
        return try {
            if (service.getScope().contains(packageName)) {
                LogX.d(TAG, "Scope already exists: $packageName")
                return true
            }
            service.requestScope(packageName, object : XposedService.OnScopeEventListener {
                override fun onScopeRequestPrompted(packageName: String) {
                    LogX.d(TAG, "Scope request prompted: $packageName（若此后无下文，检查通知权限）")
                }

                override fun onScopeRequestApproved(packageName: String) {
                    LogX.d(TAG, "Scope request approved: $packageName")
                }

                override fun onScopeRequestDenied(packageName: String) {
                    LogX.w(TAG, "Scope request denied: $packageName")
                }

                override fun onScopeRequestTimeout(packageName: String) {
                    LogX.w(TAG, "Scope request timeout: $packageName")
                }

                override fun onScopeRequestFailed(packageName: String, message: String) {
                    LogX.e(TAG, "Scope request failed: $packageName, reason=$message")
                }
            })
            true
        } catch (e: Exception) {
            LogX.e(TAG, "addScope failed: ${e.message}")
            false
        }
    }

    fun removeScope(packageName: String): Boolean {
        val err = removeScopeWithError(packageName)
        if (err == null) {
            LogX.d(TAG, "removeScope success: $packageName")
            return true
        }
        LogX.e(TAG, "removeScope failed: $err")
        return false
    }

    fun getScope(): List<String> = listScope()

    fun isAvailable(): Boolean = xposedService != null
}
