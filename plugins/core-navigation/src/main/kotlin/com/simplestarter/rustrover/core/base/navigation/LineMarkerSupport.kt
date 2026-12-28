package com.simplestarter.rustrover.core.base.navigation

import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.psi.PsiElement
import com.intellij.ui.awt.RelativePoint
import java.awt.event.MouseEvent

fun anchorsByOffset(elements: List<PsiElement>): Map<Int, PsiElement> {
    val anchors = HashMap<Int, PsiElement>()
    for (element in elements) {
        val offset = element.textRange.startOffset
        val existing = anchors[offset]
        if (existing == null || (existing.firstChild != null && element.firstChild == null)) {
            anchors[offset] = element
        }
    }
    return anchors
}

fun navigateToTargets(targets: List<NavigationTarget>, title: String, event: MouseEvent?) {
    if (targets.isEmpty()) return
    if (targets.size == 1) {
        targets[0].navigate(true)
        return
    }
    val entries = targets.map { PopupEntry(it.toString(), it) }
    val popup = JBPopupFactory.getInstance()
        .createPopupChooserBuilder(entries)
        .setTitle(title)
        .setItemChosenCallback { it.target.navigate(true) }
        .createPopup()
    if (event != null) {
        popup.show(RelativePoint(event))
    } else {
        popup.showInFocusCenter()
    }
}

private data class PopupEntry(val label: String, val target: NavigationTarget) {
    override fun toString(): String = label
}
