package cn.sarom.opencodeacp

import java.util.ResourceBundle

object OpenCodeBundle {
    private const val BUNDLE = "messages.messages"
    private val bundle: ResourceBundle = ResourceBundle.getBundle(BUNDLE)
    
    fun message(key: String, vararg params: Any): String {
        val value = bundle.getString(key)
        return if (params.isNotEmpty()) {
            value.format(*params)
        } else {
            value
        }
    }
}
