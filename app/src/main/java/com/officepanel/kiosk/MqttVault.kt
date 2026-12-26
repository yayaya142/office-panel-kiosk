package com.officepanel.kiosk

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.nio.ByteBuffer

/** Never expose plaintext credentials through data class toString, logs or status. */
class MqttCredentials(val user:String,val password:CharArray):AutoCloseable{
    override fun close(){password.fill('\u0000')}
}
object MqttVault {
    private const val alias="officepanel_mqtt_aes_v1"
    private val aad="officepanel-mqtt-credentials-v1".toByteArray(Charsets.UTF_8)
    @Synchronized private fun key(create:Boolean):SecretKey{
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(alias,null) as? SecretKey)?.let{return it}
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    fun seal(user:String,password:String):String{
        require(MqttSettings.credentialsValid(user,password))
        val u=user.toByteArray(Charsets.UTF_8);val p=password.toByteArray(Charsets.UTF_8)
        val plain=ByteBuffer.allocate(4+u.size+p.size).putInt(u.size).put(u).put(p).array()
        try{
            val c=Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE,key(true));c.updateAAD(aad)
            require(c.iv.size==12)
            val encrypted=c.doFinal(plain)
            return Base64.getEncoder().encodeToString(c.iv+encrypted)
        }finally{plain.fill(0);u.fill(0);p.fill(0)}
    }
    fun open(sealed:String):MqttCredentials{
        val raw=Base64.getDecoder().decode(sealed)
        require(raw.size in 29..4096)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,raw.copyOfRange(0,12)));c.updateAAD(aad)
        val plain=c.doFinal(raw,12,raw.size-12)
        try{
            val b=ByteBuffer.wrap(plain);val len=b.int
            require(len in 1 until b.remaining())
            val u=ByteArray(len);b.get(u);val p=ByteArray(b.remaining());b.get(p)
            try{return MqttCredentials(u.toString(Charsets.UTF_8),p.toString(Charsets.UTF_8).toCharArray())}
            finally{u.fill(0);p.fill(0)}
        }finally{plain.fill(0)}
    }
}
