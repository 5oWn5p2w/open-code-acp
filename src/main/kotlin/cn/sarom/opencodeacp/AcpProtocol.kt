package cn.sarom.opencodeacp

import kotlinx.serialization.Serializable

@Serializable
data class ClientCapabilitiesParams(
    val promptCapabilities: PromptCapabilitiesParams? = null
)

@Serializable
data class PromptCapabilitiesParams(
    val image: Boolean = false,
    val embeddedContext: Boolean = false
)
