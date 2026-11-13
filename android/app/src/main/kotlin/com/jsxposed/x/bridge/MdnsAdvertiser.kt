package com.jsxposed.x.bridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log

/**
 * mDNS 服务广播（DNS-SD）。
 *
 * 目的：手机 IP 变了（换 WiFi、重连路由器）时，PC 端不用改配置。
 * PC 侧按 `_jsxposedx._tcp` 搜索即可拿到当前 IP + 端口。
 *
 * 注意：
 *   - Android 的 NsdManager 在同一进程只能注册有限个服务，注册失败要能优雅降级
 *   - 服务名带设备后缀，避免同网段多台手机冲突
 *   - 端口固定 8765，但按实际监听端口传
 */
class MdnsAdvertiser(private val context: Context) {

    companion object {
        private const val TAG = "MdnsAdvertiser"
        const val SERVICE_TYPE = "_jsxposedx._tcp."
    }

    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var registeredName: String? = null

    /** 开始广播；重复调用安全（先停后起） */
    @Synchronized
    fun start(port: Int, deviceName: String? = null) {
        stop()

        val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: run {
            Log.w(TAG, "NsdManager 不可用")
            return
        }
        nsdManager = manager

        val serviceInfo = NsdServiceInfo().apply {
            serviceName = buildServiceName(deviceName)
            serviceType = SERVICE_TYPE
            setPort(port)
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                registeredName = info.serviceName
                Log.i(TAG, "mDNS 已广播: ${info.serviceName} ${info.serviceType}:${info.port}")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS 注册失败: ${info.serviceName} code=$errorCode")
                registeredName = null
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.d(TAG, "mDNS 已停止: ${info.serviceName}")
                registeredName = null
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS 注销失败 code=$errorCode")
            }
        }
        registrationListener = listener

        try {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.e(TAG, "registerService 异常", e)
        }
    }

    @Synchronized
    fun stop() {
        val manager = nsdManager
        val listener = registrationListener
        if (manager != null && listener != null) {
            runCatching { manager.unregisterService(listener) }
                .onFailure { Log.w(TAG, "unregisterService: ${it.message}") }
        }
        registrationListener = null
        registeredName = null
    }

    /** 广播名：JsxposedX-<型号>，同网段多机可区分 */
    private fun buildServiceName(deviceName: String?): String {
        val raw = deviceName?.takeIf { it.isNotBlank() }
            ?: android.os.Build.MODEL
            ?: "device"
        val safe = raw.replace(Regex("[^A-Za-z0-9\\-_.]"), "-").take(24)
        return "JsxposedX-$safe"
    }
}
