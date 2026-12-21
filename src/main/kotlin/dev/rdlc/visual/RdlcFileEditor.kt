package dev.rdlc.visual

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import java.beans.PropertyChangeListener
import java.beans.PropertyChangeSupport
import javax.swing.*

class RdlcFileEditor(private val project: Project, private val source: VirtualFile) : UserDataHolderBase(), DocumentsEditor {
    private val changes = PropertyChangeSupport(this)
    private val manager = FileDocumentManager.getInstance()
    private val document = manager.getDocument(source)
    private val designer = RdlcDesigner()
    private var syncing = false
    private var disposed = false
    private var loadedStamp = -1L
    private val reloadTimer = Timer(180) { reload() }.apply { isRepeats = false }
    private val listener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            if (!syncing) ApplicationManager.getApplication().invokeLater {
                if (!disposed && loadedStamp != document?.modificationStamp) reloadTimer.restart()
            }
        }
    }

    init {
        reload()
        designer.canvas.onModelChanged = ::write
        document?.addDocumentListener(listener, this)
    }

    private fun reload() {
        if (disposed || project.isDisposed) return
        reloadTimer.stop()
        loadedStamp = document?.modificationStamp ?: -1L
        designer.load(document?.text.orEmpty())
    }

    private fun write() {
        val doc = document ?: return
        if (disposed || project.isDisposed) return
        if (doc.modificationStamp != loadedStamp || !manager.requestWriting(doc, project) || !doc.isWritable) {
            reload()
            designer.message("Edit skipped. The XML changed or the file is read-only.")
            return
        }
        try {
            val xml = designer.model.toXml() ?: return
            val current = doc.text
            if (xml == current) return
            // Replace only the changed range so Rider can retain caret and folding positions.
            val start = current.commonPrefixWith(xml).length
            val tail = minOf(current.commonSuffixWith(xml).length, minOf(current.length, xml.length) - start)
            syncing = true
            WriteCommandAction.runWriteCommandAction(project, "Edit RDLC report", null, Runnable {
                if (doc.modificationStamp == loadedStamp) {
                    doc.replaceString(start, current.length - tail, xml.substring(start, xml.length - tail))
                    loadedStamp = doc.modificationStamp
                }
            }, *emptyArray<com.intellij.psi.PsiFile>())
            if (doc.modificationStamp != loadedStamp) reload()
        } catch (e: Exception) {
            reload()
            designer.message("Could not apply edit. ${e.message}")
        } finally {
            syncing = false
        }
    }

    override fun getComponent() = designer
    override fun getPreferredFocusedComponent() = designer.canvas
    override fun getName() = "RDLC Design"
    override fun getFile() = source
    override fun getDocuments() = listOfNotNull(document).toTypedArray()
    override fun setState(state: FileEditorState) {}
    override fun isModified() = document?.let { manager.isDocumentUnsaved(it) } == true
    override fun isValid() = source.isValid && !disposed
    override fun selectNotify() { if (loadedStamp != document?.modificationStamp) reload() }
    override fun deselectNotify() { designer.canvas.finishEdit(true) }
    override fun addPropertyChangeListener(listener: PropertyChangeListener) = changes.addPropertyChangeListener(listener)
    override fun removePropertyChangeListener(listener: PropertyChangeListener) = changes.removePropertyChangeListener(listener)
    override fun dispose() {
        disposed = true
        reloadTimer.stop()
    }
}
