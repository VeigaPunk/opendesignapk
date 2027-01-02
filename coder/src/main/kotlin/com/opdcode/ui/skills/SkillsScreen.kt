package com.opdcode.ui.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.skills.Skill
import com.opdcode.engine.skills.SkillOffer
import com.opdcode.engine.skills.SkillShopFailed
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SearchField
import com.opdcode.ui.common.shortCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val TOPICS = listOf("Landing pages", "Interface design", "Accessibility", "Copywriting", "Python", "Testing", "Code review", "Games", "Data analysis", "SEO", "Writing skills")

/** What the store shows below its search field. */
private sealed interface Shelf {
    data object Empty : Shelf
    data object Looking : Shelf
    class Found(val offers: List<SkillOffer>) : Shelf
    class Failed(val reason: String) : Shelf
}

/** The person's own skills, and the store to add public ones from. */
@Composable
fun SkillsScreen(onBack: () -> Unit, onNew: () -> Unit, onEdit: (String) -> Unit, onOffer: (SkillOffer) -> Unit) {
    val graph = LocalGraph.current
    val skills by graph.skills.skills.collectAsState()
    val list = rememberLazyListState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var words by rememberSaveable { mutableStateOf("") }
    var again by remember { mutableIntStateOf(0) }
    var shelf by remember { mutableStateOf<Shelf>(Shelf.Empty) }
    LaunchedEffect(words, again) {
        if (words.trim().length < 2) {
            shelf = Shelf.Empty
            return@LaunchedEffect
        }
        shelf = Shelf.Looking
        // A search for every letter would be a waste.
        delay(450)
        shelf = try {
            Shelf.Found(graph.skillShop.find(words))
        } catch (e: SkillShopFailed) {
            Shelf.Failed(e.message.orEmpty())
        }
    }
    Scaffold(
        topBar = { OpdBar("Skills", list.canScrollBackward, onBack) },
        floatingActionButton = {
            // The button hides its text from a screen reader, which reads the icon's description instead.
            if (tab == 0) ExtendedFloatingActionButton(onClick = onNew, icon = { Icon(Icons.Outlined.Add, contentDescription = "New skill") }, text = { Text("New skill") })
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(bottom = OpdSpacing.xxl * 3)) {
                item(key = "tabs") { OpdSegmentedChoice(listOf("My skills", "Store"), tab, { tab = it }, Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) }
                if (tab == 0) mine(skills, onEdit) { tab = 1 } else store(words, { words = it }, shelf, skills, onOffer) { again++ }
            }
        }
    }
}

private fun LazyListScope.mine(skills: List<Skill>, onEdit: (String) -> Unit, onStore: () -> Unit) {
    item(key = "about") {
        Quiet(
            "A skill is a set of instructions for one kind of work. Type / and its name in a message to use it. " +
                "The model also picks a fitting one by itself when its switch is on, unless it is a model that cannot use tools.",
            Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        )
    }
    if (skills.isEmpty()) {
        item(key = "none") {
            Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.lg)) {
                Text("No skills yet", style = MaterialTheme.typography.titleMedium)
                Quiet("Write your own, or add one that others have published.")
                TextButton(onClick = onStore, contentPadding = PaddingValues(0.dp)) { Text("Look in the store") }
            }
        }
    }
    items(skills, key = { "mine-${it.name}" }) { MySkill(it) { onEdit(it.name) } }
}

@Composable
private fun MySkill(skill: Skill, onEdit: () -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Edit", onClick = onEdit).heightIn(min = 56.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
        ) {
            Text("/${skill.name}", style = MaterialTheme.typography.bodyLarge)
            if (skill.description.isNotBlank()) Quiet(skill.description, maxLines = 2)
            skill.source?.let { Quiet("From $it") }
        }
        Switch(
            checked = skill.automatic, modifier = Modifier.padding(end = OpdSpacing.lg).semantics { contentDescription = "Let the model pick ${skill.name} by itself" },
            onCheckedChange = { on ->
                scope.launch { withContext(Dispatchers.IO) { graph.skills.save(skill.copy(automatic = on), skill.name) }?.let { messages(it) } }
            },
        )
    }
}

private fun LazyListScope.store(words: String, onWords: (String) -> Unit, shelf: Shelf, skills: List<Skill>, onOffer: (SkillOffer) -> Unit, onAgain: () -> Unit) {
    item(key = "search") {
        Column(Modifier.padding(vertical = OpdSpacing.sm)) {
            SearchField(words, onWords, "What should it be good at?", Modifier.padding(horizontal = OpdSpacing.lg))
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) { TOPICS.forEach { topic -> SuggestionChip(onClick = { onWords(topic) }, label = { Text(topic) }, shape = CircleShape) } }
        }
    }
    when (shelf) {
        Shelf.Empty -> item(key = "hint") { Quiet("Searches the public directory skills.sh. You can also paste the link of a public GitHub repository.", Modifier.padding(horizontal = OpdSpacing.lg)) }
        Shelf.Looking -> item(key = "looking") { Box(Modifier.fillMaxWidth().padding(OpdSpacing.xl), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        is Shelf.Failed -> item(key = "failed") {
            Column(Modifier.padding(horizontal = OpdSpacing.lg).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text("The store did not answer", color = MaterialTheme.colorScheme.error)
                Quiet(shelf.reason)
                TextButton(onClick = onAgain, contentPadding = PaddingValues(0.dp)) { Text("Try again") }
            }
        }
        is Shelf.Found -> {
            if (shelf.offers.isEmpty()) item(key = "nothing") { Quiet("No skills found.", Modifier.padding(horizontal = OpdSpacing.lg)) }
            items(shelf.offers) { offer -> OfferRow(offer, skills) { onOffer(offer) } }
        }
    }
}

/** A public skill in a list, which a tap leads to. Skills of one repository can share a name, so their folder is there too. */
@Composable
internal fun OfferRow(offer: SkillOffer, skills: List<Skill>, onClick: () -> Unit) {
    val added = skills.any { it.source == offer.source && it.name == Skill.cleanName(offer.name) }
    Column(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Read it", onClick = onClick).heightIn(min = 56.dp)
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
    ) {
        Text(offer.name, style = MaterialTheme.typography.bodyLarge)
        Quiet(
            listOfNotNull(
                if (offer.forThisApp) "made for OPD Code" else null, offer.path?.substringBeforeLast('/', "")?.ifEmpty { null } ?: offer.source,
                offer.installs?.let { "${shortCount(it)} installs" }, if (added) "added" else null,
            ).joinToString(" · "),
        )
    }
}
