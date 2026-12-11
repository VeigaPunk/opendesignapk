@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)
package com.opdapk.core.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import com.opdapk.core.designsystem.schema.BooleanControl
import com.opdapk.core.designsystem.schema.ChoiceField
import com.opdapk.core.designsystem.schema.FormRow
import com.opdapk.core.designsystem.schema.GroupField
import com.opdapk.core.designsystem.schema.MultiChoiceField
import com.opdapk.core.designsystem.schema.NumberControl
import com.opdapk.core.designsystem.schema.NumberField
import com.opdapk.core.designsystem.schema.OneOfField
import com.opdapk.core.designsystem.schema.ReadOnlyField
import com.opdapk.core.designsystem.schema.SchemaField
import com.opdapk.core.designsystem.schema.SchemaFields
import com.opdapk.core.designsystem.schema.SchemaFormState
import com.opdapk.core.designsystem.schema.SchemaValues
import com.opdapk.core.designsystem.schema.SwitchField
import com.opdapk.core.designsystem.schema.TextField
import com.opdapk.core.designsystem.schema.validate
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.roundToLong

/**
 * Schema-driven parameter form for an AMR `input_schema`.
 *
 * The form is controlled: [values] is the single source of truth and every edit calls [onChange]
 * with the complete updated object. Widget choice follows the schema rather than the key name —
 * `const` is read-only, small string enums are segmented buttons, larger or numeric enums are
 * dropdowns, bounded integers are steppers and floats up to a small span are sliders, a boolean
 * with a published default is a switch while one without stays tri-state (Unset/On/Off), enum
 * arrays are filter chips, nested objects become titled, collapsible groups, and an object `oneOf`
 * becomes a single dropdown that writes the whole object.
 *
 * [excludedKeys] are owned by another control (generally a reference picker) and are neither
 * rendered nor validated. [unsupported] maps a field name (or dotted group path) to the reason the
 * gateway cannot forward it; those fields stay visible as disabled rows so the user sees why the
 * schema promises more than the request can send, and they are excluded from validation.
 *
 * [defaults] carries caller-resolved defaults (for example capabilities defaults the schema itself
 * does not publish). A published `default` is preselected for display and caller defaults fill in
 * only when the schema has none; neither is written into [values]. [onChange] keeps receiving the
 * complete current state, so untouched optional keys stay absent and the caller merges the defaults
 * it wants to send.
 *
 * Validation messages come from the pure [validate] function and render under the field that
 * produced them. Every row keeps at least a 48 dp interactive height and no row fixes a height, so
 * the form survives font scale 2.0 and landscape.
 */
@Composable
fun SchemaForm(
    schema: JsonObject,
    values: JsonObject,
    onChange: (JsonObject) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    excludedKeys: Set<String> = emptySet(),
    unsupported: Map<String, String> = emptyMap(),
    defaults: JsonObject = JsonObject(emptyMap()),
) {
    val fields = remember(schema, excludedKeys) { SchemaFields.extract(schema, excludedKeys) }
    val rows = remember(fields, unsupported) { SchemaFormState.rows(fields, unsupported) }
    val errors = remember(schema, values, excludedKeys, unsupported) {
        validate(schema, values, excludedKeys, unsupported)
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        for (row in rows) {
            FormRowContent(
                row = row,
                values = values,
                defaults = defaults,
                errors = errors,
                enabled = enabled,
                excludedKeys = excludedKeys,
                unsupported = unsupported,
                onChange = onChange,
            )
        }
    }
}

@Composable
private fun FormRowContent(
    row: FormRow,
    values: JsonObject,
    defaults: JsonObject,
    errors: Map<String, String>,
    enabled: Boolean,
    excludedKeys: Set<String>,
    unsupported: Map<String, String>,
    onChange: (JsonObject) -> Unit,
) {
    when (row) {
        is FormRow.Unsupported -> UnsupportedRow(row.field, row.reason)
        is FormRow.Editable -> FieldRow(
            field = row.field,
            path = row.path,
            values = values,
            defaults = defaults,
            errors = errors,
            enabled = enabled,
            excludedKeys = excludedKeys,
            unsupported = unsupported,
            onChange = onChange,
        )
    }
}

@Composable
private fun FieldRow(
    field: SchemaField,
    path: String,
    values: JsonObject,
    defaults: JsonObject,
    errors: Map<String, String>,
    enabled: Boolean,
    excludedKeys: Set<String>,
    unsupported: Map<String, String>,
    onChange: (JsonObject) -> Unit,
) {
    val error = errors[path]
    when (field) {
        is ReadOnlyField -> ReadOnlyRow(field, error)
        is ChoiceField -> ChoiceRow(field, values, defaults, error, enabled, onChange)
        is NumberField -> NumberRow(field, values, defaults, error, enabled, onChange)
        is SwitchField -> when (field.control) {
            BooleanControl.Switch -> SwitchRow(field, values, defaults, error, enabled, onChange)
            BooleanControl.TriState -> TriStateRow(field, values, error, enabled, onChange)
        }
        is TextField -> TextRow(field, values, defaults, error, enabled, onChange)
        is MultiChoiceField -> MultiChoiceRow(field, values, defaults, error, enabled, onChange)
        is GroupField -> GroupRow(
            field = field,
            path = path,
            values = values,
            defaults = defaults,
            errors = errors,
            enabled = enabled,
            excludedKeys = excludedKeys,
            unsupported = unsupported,
            onChange = onChange,
        )
        is OneOfField -> OneOfRow(field, values, error, enabled, onChange)
    }
}

/**
 * A schema field the gateway refuses to forward. It keeps its label and the gateway's reason, is
 * announced as disabled, and has no control because no edit could reach the provider.
 */
@Composable
private fun UnsupportedRow(field: SchemaField, reason: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .semantics { disabled() }
            .padding(vertical = OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(
            text = field.title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReadOnlyRow(field: ReadOnlyField, error: String?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = field.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(OpdSpacing.md))
            Text(
                text = field.value,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.End,
            )
        }
        FieldSupport(error, field.description)
    }
}

@Composable
private fun ChoiceRow(
    field: ChoiceField,
    values: JsonObject,
    defaults: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    val selected = field.options.firstOrNull {
        it.value == SchemaFormState.effective(field, values, defaults)
    }
    if (field.segmented) {
        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            FieldTitle(field.title, field.required)
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                field.options.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = selected?.value == option.value,
                        onClick = {
                            if (enabled) {
                                onChange(SchemaValues.set(values, field.key, option.value))
                            }
                        },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = field.options.size,
                        ),
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        label = { Text(option.label) },
                    )
                }
            }
            FieldSupport(error, field.description)
        }
    } else {
        DropdownField(
            label = field.title,
            required = field.required,
            description = field.description,
            error = error,
            enabled = enabled,
            options = field.options.map { it.label },
            selectedLabel = selected?.label.orEmpty(),
            onSelect = { index ->
                onChange(SchemaValues.set(values, field.key, field.options[index].value))
            },
        )
    }
}

@Composable
private fun NumberRow(
    field: NumberField,
    values: JsonObject,
    defaults: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    val effective = SchemaFormState.effective(field, values, defaults)
    val stored = (effective as? JsonPrimitive)?.doubleOrNull
    if (field.control == NumberControl.Slider) {
        SliderRow(field, values, error, enabled, stored, onChange)
    } else {
        NumericFieldRow(field, values, error, enabled, stored, onChange)
    }
}

@Composable
private fun SliderRow(
    field: NumberField,
    values: JsonObject,
    error: String?,
    enabled: Boolean,
    initial: Double?,
    onChange: (JsonObject) -> Unit,
) {
    val minimum = field.minimum ?: 0.0
    val maximum = field.maximum ?: 1.0
    val snap: (Double) -> Double = { raw ->
        if (field.stepped) {
            snapToStep(raw, minimum, field.step, field.integer)
        } else {
            snapNumber(raw, field.integer)
        }
    }
    val value = snap(initial ?: minimum).coerceIn(minimum, maximum)
    val steps = if (field.stepped) {
        (((maximum - minimum) / field.step).roundToLong().toInt() - 1).coerceAtLeast(0)
    } else {
        0
    }
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FieldTitle(field.title, field.required, modifier = Modifier.weight(1f))
            Text(
                text = visibleNumber(value, field.integer),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { raw ->
                if (enabled) {
                    val next = snap(raw.toDouble()).coerceIn(minimum, maximum)
                    onChange(
                        SchemaValues.set(
                            values,
                            field.key,
                            SchemaValues.numberPrimitive(next, field.integer),
                        ),
                    )
                }
            },
            valueRange = minimum.toFloat()..maximum.toFloat(),
            steps = steps,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        )
        FieldSupport(error, field.description)
    }
}

@Composable
private fun NumericFieldRow(
    field: NumberField,
    values: JsonObject,
    error: String?,
    enabled: Boolean,
    stored: Double?,
    onChange: (JsonObject) -> Unit,
) {
    val externalText = stored?.let { visibleNumber(it, field.integer) }.orEmpty()
    var text by remember(field.key) { mutableStateOf(externalText) }
    var focused by remember(field.key) { mutableStateOf(false) }
    // Sync only while the field is idle: an effect that ran between two keystrokes would otherwise
    // restore the previous value and eat the newer digit.
    LaunchedEffect(externalText, focused) {
        if (!focused) {
            val typed = text.trim().toDoubleOrNull()
            val external = externalText.toDoubleOrNull()
            if (typed != external) text = externalText
        }
    }
    val supporting = supportingText(error, field.description)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { input ->
                text = input
                val trimmed = input.trim()
                when {
                    trimmed.isEmpty() -> onChange(SchemaValues.remove(values, field.key))
                    field.integer -> trimmed.toLongOrNull()?.let { parsed ->
                        onChange(SchemaValues.setInteger(values, field.key, parsed))
                    }

                    else -> trimmed.toDoubleOrNull()?.let { parsed ->
                        onChange(SchemaValues.setNumber(values, field.key, parsed))
                    }
                }
            },
            enabled = enabled,
            label = { FieldLabel(field.title, field.required, LocalTextStyle.current) },
            isError = error != null,
            supportingText = supporting,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (field.integer) KeyboardType.Number else KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = OpdSpacing.touchTarget)
                .onFocusChanged { focused = it.isFocused },
        )

        IconButton(
            onClick = {
                val base = text.trim().toDoubleOrNull() ?: stored ?: field.minimum ?: 0.0
                val next = clamp(
                    snapToStep(base + field.step, field.minimum ?: base, field.step, field.integer),
                    field.minimum,
                    field.maximum,
                )
                text = visibleNumber(next, field.integer)
                onChange(
                    SchemaValues.set(
                        values,
                        field.key,
                        SchemaValues.numberPrimitive(next, field.integer),
                    ),
                )
            },
            enabled = enabled,
            modifier = Modifier.size(OpdSpacing.touchTarget),
        ) {
            Icon(Icons.Outlined.Add, contentDescription = "Increase ${field.title}")
        }
        IconButton(
            onClick = {
                val base = text.trim().toDoubleOrNull() ?: stored ?: field.minimum ?: 0.0
                val next = clamp(
                    snapToStep(base - field.step, field.minimum ?: base, field.step, field.integer),
                    field.minimum,
                    field.maximum,
                )
                text = visibleNumber(next, field.integer)
                onChange(
                    SchemaValues.set(
                        values,
                        field.key,
                        SchemaValues.numberPrimitive(next, field.integer),
                    ),
                )
            },
            enabled = enabled,
            modifier = Modifier.size(OpdSpacing.touchTarget),
        ) {
            Icon(Icons.Outlined.Remove, contentDescription = "Decrease ${field.title}")
        }
    }
}

@Composable
private fun SwitchRow(
    field: SwitchField,
    values: JsonObject,
    defaults: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    val effective = SchemaFormState.effective(field, values, defaults)
    val checked = field.lockedValue
        ?: (effective as? JsonPrimitive)?.booleanOrNull
        ?: field.default
        ?: false
    val interactive = enabled && field.lockedValue == null
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget)
                .toggleable(value = checked, enabled = interactive, role = Role.Switch) { next ->
                    onChange(SchemaValues.setBoolean(values, field.key, next))
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FieldLabel(field.title, field.required, MaterialTheme.typography.bodyLarge)
                if (!field.description.isNullOrBlank()) {
                    Text(
                        text = field.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Switch(checked = checked, onCheckedChange = null, enabled = interactive)
        }
        if (error != null) FieldSupport(error, null)
    }
}

/**
 * A boolean with no published default: the user can leave the provider's own default in place
 * (Unset), or send an explicit On/Off. Guessing here would change provider behaviour.
 */
@Composable
private fun TriStateRow(
    field: SwitchField,
    values: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    // Unset is the absence of the key itself. A caller-supplied default must not make "Unset"
    // unrepresentable, so tri-state reads the controlled values only.
    val selected = (values[field.key] as? JsonPrimitive)?.booleanOrNull
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        FieldTitle(field.title, field.required)
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            TriStateOption.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = selected == option.value,
                    onClick = {
                        if (enabled) {
                            when (val next = option.value) {
                                null -> onChange(SchemaValues.remove(values, field.key))
                                else -> onChange(SchemaValues.setBoolean(values, field.key, next))
                            }
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = TriStateOption.entries.size,
                    ),
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    label = { Text(option.label) },
                )
            }
        }
        FieldSupport(error, field.description)
    }
}

private enum class TriStateOption(val label: String, val value: Boolean?) {
    UNSET("Unset", null),
    ON("On", true),
    OFF("Off", false),
}

@Composable
private fun TextRow(
    field: TextField,
    values: JsonObject,
    defaults: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    val effective = SchemaFormState.effective(field, values, defaults)
    val text = (effective as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    OutlinedTextField(
        value = text,
        onValueChange = { input ->
            if (enabled) onChange(SchemaValues.setString(values, field.key, input))
        },
        enabled = enabled,
        label = { FieldLabel(field.title, field.required, LocalTextStyle.current) },
        isError = error != null,
        supportingText = supportingText(error, field.description),
        minLines = 1,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (field.uri) KeyboardType.Uri else KeyboardType.Text,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MultiChoiceRow(
    field: MultiChoiceField,
    values: JsonObject,
    defaults: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    val effective = SchemaFormState.effective(field, values, defaults)
    val selected = ((effective as? JsonArray) ?: JsonArray(emptyList()))
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content }
        .toSet()
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        FieldTitle(field.title, field.required)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            for (option in field.options) {
                val isSelected = option.label in selected
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        if (enabled) {
                            val next = if (isSelected) {
                                selected - option.label
                            } else {
                                selected + option.label
                            }
                            val items = field.options
                                .filter { it.label in next }
                                .map { it.value }
                            if (items.isEmpty()) {
                                onChange(SchemaValues.remove(values, field.key))
                            } else {
                                onChange(SchemaValues.setArray(values, field.key, items))
                            }
                        }
                    },
                    label = { Text(option.label) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
        FieldSupport(error, field.description)
    }
}

@Composable
private fun GroupRow(
    field: GroupField,
    path: String,
    values: JsonObject,
    defaults: JsonObject,
    errors: Map<String, String>,
    enabled: Boolean,
    excludedKeys: Set<String>,
    unsupported: Map<String, String>,
    onChange: (JsonObject) -> Unit,
) {
    val nested = SchemaValues.nested(values, field.key)
    val nestedDefaults = defaults.obj(field.key) ?: JsonObject(emptyMap())
    val rows = SchemaFormState.rows(field.fields, unsupported, prefix = path)
    var expanded by remember(path, field.required) { mutableStateOf(field.required) }
    val hiddenError = !expanded && rows.any { errors.containsKey(it.path) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget)
                        .clickable(role = Role.Button) { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        FieldLabel(field.title, field.required, MaterialTheme.typography.titleSmall)
                        if (hiddenError) {
                            Text(
                                text = "Some fields need attention",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (expanded) {
                            "Hide ${field.title}"
                        } else {
                            "Show ${field.title}"
                        },
                    )
                }
                FieldSupport(errors[path], field.description)
            }
            if (expanded) {
                for (row in rows) {
                    FormRowContent(
                        row = row,
                        values = nested,
                        defaults = nestedDefaults,
                        errors = errors,
                        enabled = enabled,
                        excludedKeys = excludedKeys,
                        unsupported = unsupported,
                        onChange = { updated ->
                            if (updated.isEmpty()) {
                                onChange(SchemaValues.remove(values, field.key))
                            } else {
                                onChange(SchemaValues.setObject(values, field.key, updated))
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun OneOfRow(
    field: OneOfField,
    values: JsonObject,
    error: String?,
    enabled: Boolean,
    onChange: (JsonObject) -> Unit,
) {
    val current = SchemaValues.objectValue(values, field.key)
    val selected = field.options.firstOrNull { it.values == current }
    DropdownField(
        label = field.title,
        required = field.required,
        description = field.description,
        error = error,
        enabled = enabled,
        options = field.options.map { it.label },
        selectedLabel = selected?.label.orEmpty(),
        onSelect = { index ->
            onChange(SchemaValues.setObject(values, field.key, field.options[index].values))
        },
    )
}

@Composable
private fun DropdownField(
    label: String,
    required: Boolean,
    description: String?,
    error: String?,
    enabled: Boolean,
    options: List<String>,
    selectedLabel: String,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { FieldLabel(label, required, LocalTextStyle.current) },
            isError = error != null,
            supportingText = supportingText(error, description),
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
    }
}

/**
 * Field label with a visible required marker. The marker's TalkBack description is "required", so
 * the requirement is announced instead of leaving a bare asterisk.
 */
@Composable
private fun FieldLabel(
    text: String,
    required: Boolean,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Text(
        text = if (required) "$text *" else text,
        style = style,
        modifier = if (required) {
            modifier.semantics { contentDescription = "$text, required" }
        } else {
            modifier
        },
    )
}

@Composable
private fun FieldTitle(text: String, required: Boolean = false, modifier: Modifier = Modifier) {
    FieldLabel(text, required, MaterialTheme.typography.labelLarge, modifier)
}

@Composable
private fun FieldSupport(error: String?, description: String?) {
    if (error != null) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    } else if (!description.isNullOrBlank()) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun supportingText(error: String?, description: String?): (@Composable () -> Unit)? =
    if (error != null || !description.isNullOrBlank()) {
        { FieldSupport(error, description) }
    } else {
        null
    }

private fun snapNumber(value: Double, integer: Boolean): Double =
    if (integer) value.roundToLong().toDouble() else (value * 1000.0).roundToLong() / 1000.0

/** Snap a value onto [step] counted from [minimum], keeping integer values exact. */
private fun snapToStep(value: Double, minimum: Double, step: Double, integer: Boolean): Double {
    if (step <= 0.0) return snapNumber(value, integer)
    val steps = ((value - minimum) / step).roundToLong()
    val snapped = minimum + steps * step
    return if (integer) snapped.roundToLong().toDouble() else snapNumber(snapped, integer)
}

private fun clamp(value: Double, minimum: Double?, maximum: Double?): Double {
    var result = value
    if (minimum != null && result < minimum) result = minimum
    if (maximum != null && result > maximum) result = maximum
    return result
}

private fun visibleNumber(value: Double, integer: Boolean): String {
    if (integer) return value.roundToLong().toString()
    val snapped = snapNumber(value, integer)
    return if (snapped % 1.0 == 0.0) snapped.toLong().toString() else snapped.toString()
}
