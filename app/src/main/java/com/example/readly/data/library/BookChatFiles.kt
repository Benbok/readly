package com.example.readly.data.library

import android.content.Context
import android.util.AtomicFile
import java.io.File

/*
 * Локальные производные данные книжного ассистента. Все файлы лежат в noBackupFilesDir
 * и удаляются вместе с книгой. Старый файл прототипа сохраняется до успешной миграции.
 */
internal fun bookChatFile(context: Context, id: String) = File(context.noBackupFilesDir, "book-chat-v1-$id.json")
internal fun bookChatHistoryFile(context: Context, id: String) = File(context.noBackupFilesDir, "book-chat-v2-$id.json")
internal fun bookTextIndexFile(context: Context, id: String) = File(context.noBackupFilesDir, "book-text-v1-$id.json")
internal fun readingCoverageFile(context: Context, id: String) = File(context.noBackupFilesDir, "book-coverage-v1-$id.json")

internal fun infothequeFile(context: Context, id: String) = File(context.noBackupFilesDir, "infotheque-$id.bin")

internal fun chatDerivedFiles(context: Context, id: String): List<File> = listOf(
    infothequeFile(context, id),
    bookChatFile(context, id),
    bookChatHistoryFile(context, id),
    bookTextIndexFile(context, id),
    readingCoverageFile(context, id),
).flatMap { file -> listOf(file, File("${file.path}.bak"), File("${file.path}.new")) }

/** Атомарная запись JSON только пока книга есть в каталоге. Возвращает false, если запись запрещена. */
internal fun writeChatFile(file: File, bytes: ByteArray, allowed: () -> Boolean): Boolean {
    val atomic = AtomicFile(file)
    val stream = atomic.startWrite()
    return try {
        stream.write(bytes)
        atomic.finishWrite(stream)
        true
    } catch (error: Exception) {
        atomic.failWrite(stream)
        throw error
    }
}
