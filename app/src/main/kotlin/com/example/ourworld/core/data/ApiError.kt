package com.example.ourworld.core.data

// 仅传递面向用户的安全错误文案，不透传外部服务响应。
enum class ApiIssue { NO_HTTP_RESPONSE, RESPONSE_INTERRUPTED, WHITESPACE_ONLY, INVALID_PUBLIC_CONTENT }
class ApiError(val status: Int, message: String,val issue:ApiIssue?=null) : Exception(message)
