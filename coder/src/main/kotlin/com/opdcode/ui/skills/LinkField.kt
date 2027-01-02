package com.opdcode.ui.skills

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.skills.Skill
import com.opdcode.engine.skills.SkillOffer
import com.opdcode.engine.skills.SkillShop
import com.opdcode.engine.skills.SkillShopFailed
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.keys.clipboardText
import kotlinx.coroutines.delay

/** A reference typed letter by letter looks complete long before it is. */
private const val TYPING_PAUSE = 1_200L

/**
 * Takes the link or the short name of a public skill and leads to it: straight to its text when there is no doubt
 * which one is meant, and otherwise by a list to pick from.
 */
@Composable
internal fun LinkField(text: String, onText: (String) -> Unit, skills: List<Skill>, onOffer: (SkillOffer) -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val messages = LocalMessages.current
    val link = remember(text) { SkillShop.link(text, short = true) }
    var offers by remember { mutableStateOf<List<SkillOffer>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var looking by remember { mutableStateOf(false) }
    // Typed and not pasted, so more may follow. Pressing Go on the keyboard ends the wait.
    var typing by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    // What has led to a skill once does not do so again when the person comes back.
    var opened by rememberSaveable { mutableStateOf<String?>(null) }

    fun take(next: String) {
        typing = next.length - text.length in -1..2
        onText(next.replace('\n', ' '))
    }

    LaunchedEffect(link, again) {
        offers = null
        failure = null
        looking = false
        if (link == null) return@LaunchedEffect
        if (typing) delay(TYPING_PAUSE)
        looking = true
        try {
            val found = graph.skillShop.open(link)
            offers = found
            val meant = found.singleOrNull() ?: found.singleOrNull { it.forThisApp }
            if (meant != null && opened != link.toString()) {
                opened = link.toString()
                onOffer(meant)
            }
        } catch (e: SkillShopFailed) {
            failure = e.message
        } finally {
            looking = false
        }
    }

    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            text, ::take, Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.lg), label = { Text("Link or owner/repo") }, singleLine = true,
            supportingText = {
                Text(if (text.isNotBlank() && link == null) "This is not a link to GitHub or skills.sh yet" else "Adds a ready skill, such as github.com/owner/repo. Or write your own below.")
            },
            trailingIcon = {
                when {
                    looking -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    text.isNotEmpty() -> IconButton(onClick = { onText("") }) { Icon(Icons.Outlined.Close, contentDescription = "Clear the link") }
                    else -> IconButton(onClick = {
                        val copied = clipboardText(context).trim()
                        if (SkillShop.link(copied, short = true) == null) messages("There is no link to a skill on the clipboard.") else take(copied)
                    }) { Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste a link") }
                }
            },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = {
                typing = false
                opened = null
                again++
            }),
        )
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            failure?.let {
                Row(Modifier.padding(horizontal = OpdSpacing.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    Text(it, Modifier.weight(1f), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        typing = false
                        again++
                    }, contentPadding = PaddingValues(OpdSpacing.sm)) { Text("Try again") }
                }
            }
            offers?.let { found ->
                Quiet(
                    when (found.size) {
                        0 -> "There is no skill here. A skill is a folder with a SKILL.md file."
                        1 -> "One skill found"
                        else -> "${found.size} skills found. Tap one to read it."
                    },
                    Modifier.padding(horizontal = OpdSpacing.lg),
                )
            }
        }
        offers?.take(MOST_SHOWN)?.forEach { OfferRow(it, skills) { onOffer(it) } }
        offers?.let { if (it.size > MOST_SHOWN) Quiet("${it.size - MOST_SHOWN} more are in the Store when you paste the link there.", Modifier.padding(horizontal = OpdSpacing.lg)) }
    }
}

/** The form below is not a list that could hold hundreds. */
private const val MOST_SHOWN = 30
