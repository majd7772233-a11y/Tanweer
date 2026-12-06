package com.magd.tanweer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.magd.tanweer.ui.theme.*

data class CatchupStatItem(
    val key: String,
    val icon: String,
    val count: Int,
    val label: String,
    val color: Color,
    val isSelected: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CatchupStatsGrid(
    items: List<CatchupStatItem>,
    onItemClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        maxItemsInEachRow = 2,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { item ->
            CatchupStatCard(
                item = item,
                modifier = Modifier.fillMaxWidth(0.48f),
                onClick = { onItemClick(item.key) }
            )
        }
    }
}

@Composable
private fun CatchupStatCard(
    item: CatchupStatItem,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .heightIn(min = 104.dp)
            .clip(shape)
            .background(if (item.isSelected) item.color.copy(alpha = 0.25f) else GlassSurface)
            .border(
                1.dp,
                if (item.isSelected) item.color else GlassBorderSubtle,
                shape
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp)
            .testTag("catchup-stat-card-${item.key}"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(text = item.icon, fontSize = tanweerTextSize(18f))
            Text(
                text = item.count.toString(),
                fontSize = tanweerTextSize(16f),
                fontWeight = FontWeight.Bold,
                color = if (item.isSelected) item.color else TextPrimary
            )
            Text(
                text = item.label,
                modifier = Modifier.fillMaxWidth(),
                fontSize = tanweerTextSize(10f),
                color = if (item.isSelected) item.color else TextSecondary,
                textAlign = TextAlign.Center,
                softWrap = true
            )
        }
    }
}
