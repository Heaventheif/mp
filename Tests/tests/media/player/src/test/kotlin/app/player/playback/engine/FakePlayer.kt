package app.player.playback.engine

import androidx.media3.common.Player
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/**
 * Minimal dynamic-proxy [Player] for JVM tests: zero-arg property getters read
 * from a mutable value map, one-arg property setters write to it, and every
 * other method returns a type-appropriate default without side effects. No
 * playback, no threads - deterministic by construction.
 */
object FakePlayer {

    fun create(initial: Map<String, Any?> = emptyMap()): Player {
        val values = ConcurrentHashMap<String, Any?>(initial)
        return Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
            InvocationHandler { proxy, method, args -> invoke(proxy, values, method, args) }
        ) as Player
    }

    private fun invoke(
        proxy: Any,
        values: ConcurrentHashMap<String, Any?>,
        method: Method,
        args: Array<out Any?>?
    ): Any? {
        when (method.name) {
            "toString" -> return "FakePlayer"
            "hashCode" -> return System.identityHashCode(proxy)
            "equals" -> return proxy === (args?.getOrNull(0) ?: return false)
        }
        val argc = args?.size ?: 0
        val name = method.name
        if (name.startsWith("get") && name.length > 3 && argc == 0) {
            val key = name.removePrefix("get").replaceFirstChar { it.lowercase() }
            return values[key] ?: default(method.returnType)
        }
        if (name.startsWith("is") && name.length > 2 && argc == 0) {
            val key = name.removePrefix("is").replaceFirstChar { it.lowercase() }
            return values[key] ?: default(method.returnType)
        }
        if (name.startsWith("set") && name.length > 3 && argc == 1) {
            val key = name.removePrefix("set").replaceFirstChar { it.lowercase() }
            values[key] = args?.get(0)
            return null
        }
        return default(method.returnType)
    }

    private fun default(returnType: Class<*>): Any? = when (returnType) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Void.TYPE -> null
        else -> null
    }
}
