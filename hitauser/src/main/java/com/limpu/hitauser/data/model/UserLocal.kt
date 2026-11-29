package com.limpu.hitauser.data.model

import com.google.gson.Gson
import java.io.Serializable

/**
 * 缓存在本地的此用户Model
 * 暂未和服务器返回数据格式匹配，需要适配函数
 */
class UserLocal : Serializable {
    //定义性别的枚举类型
    enum class GENDER {
        MALE, FEMALE,OTHER
    }

    var username //用户名
            : String? = null
    var id //用户id
            : String? = null
    var nickname //用户昵称
            : String? = null
    var signature //用户签名
            : String? = null
    var gender //用户性别
            : GENDER? = null
    var avatar //用户头像链接
            : String? = null

    var token //保存用户登陆状态的token（重要）
            : String? = null
    var publicKey: String? = null

    var studentId: String? = null
    var school: String? = null


    /**
     * 解析服务端/本地保存的性别字符串。
     *
     * 旧实现写成 `if (gender == "MALE") MALE else FEMALE`：用户选「其他」后写入的是
     * `OTHER`，下次读取就被改写成 `FEMALE`，设置页显示与实际保存永久不一致。
     * 解析失败（null / 空串 / 未知值）保留历史行为，落回 FEMALE。
     */
    fun setGender(gender: String?) {
        this.gender = when (gender?.trim()?.uppercase(java.util.Locale.ROOT)) {
            "MALE" -> GENDER.MALE
            "OTHER" -> GENDER.OTHER
            else -> GENDER.FEMALE
        }
    }

    override fun toString(): String {
        // 手动构建JSON，避免Gson枚举序列化问题
        val sb = StringBuilder()
        sb.append("{")
        sb.append("\"username\":").append(username?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"id\":").append(id?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"nickname\":").append(nickname?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"signature\":").append(signature?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"gender\":").append(gender?.let { "\"${it.name}\"" } ?: "null").append(",")
        sb.append("\"avatar\":").append(avatar?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"token\":").append(token?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"publicKey\":").append(publicKey?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"studentId\":").append(studentId?.let { "\"$it\"" } ?: "null").append(",")
        sb.append("\"school\":").append(school?.let { "\"$it\"" } ?: "null")
        sb.append("}")
        return sb.toString()
    }

    fun isValid(): Boolean {
        return !publicKey.isNullOrEmpty() && !token.isNullOrEmpty()
    }
}