package com.officepanel.kiosk

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Private, narrowly scoped, read-only file attachments; never exposes preferences or raw logcat. */
class DiagnosticFileProvider:ContentProvider(){
    companion object {
        private fun directory(context:Context)=File(context.cacheDir,"diagnostic-exports")
        private val validName=Regex("OfficePanelKiosk-log-[0-9]{8}-[0-9]{6}-[0-9a-f]{12}\\.txt")
        fun filename()="OfficePanelKiosk-log-"+LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))+"-"+UUID.randomUUID().toString().replace("-","").take(12)+".txt"
        fun create(context:Context,report:String):Uri{
            val dir=directory(context)
            check(dir.isDirectory || dir.mkdirs())
            // Retain recent attachments for delayed recipient reads; bound cache growth.
            val old=dir.listFiles()?.filter{validName.matches(it.name)}?.sortedByDescending{it.lastModified()}.orEmpty()
            old.forEachIndexed{i,f->if(i>=19 || System.currentTimeMillis()-f.lastModified()>7*24*60*60*1000L)f.delete()}
            val file=File(dir,filename())
            file.writeText(report,Charsets.UTF_8)
            return Uri.Builder().scheme("content").authority("${context.packageName}.diagnostics").appendPath(file.name).build()
        }
    }
    override fun onCreate()=true
    private fun file(uri:Uri):File{
        val ctx=context ?: throw FileNotFoundException()
        val name=uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        if(uri.authority!="${ctx.packageName}.diagnostics" || !validName.matches(name))throw FileNotFoundException()
        val dir=directory(ctx)
        val file=File(dir,name)
        if(!file.isFile || file.canonicalFile.parentFile!=dir.canonicalFile)throw FileNotFoundException()
        return file
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException()
        return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri:Uri)="text/plain"
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val f=file(uri)
        val columns=projection ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns).apply{addRow(columns.map{when(it){OpenableColumns.DISPLAY_NAME->f.name;OpenableColumns.SIZE->f.length();else->null}})}
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
