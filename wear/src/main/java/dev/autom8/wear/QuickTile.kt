package dev.autom8.wear

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * A tile (swipe from the watch face): your first two buttons or automations by name, and "All" for the whole list.
 * Each opens the watch app and does it.
 */
class QuickTile : TileService() {
    private fun open(key: String, value: String): ModifiersBuilders.Clickable = ModifiersBuilders.Clickable.Builder().setId("$key:$value").setOnClick(
        ActionBuilders.LaunchAction.Builder().setAndroidActivity(ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(MainActivity::class.java.name)
            .addKeyToExtraMapping(key, ActionBuilders.AndroidStringExtra.Builder().setValue(value).build()).build()).build()).build()

    override fun onTileRequest(request: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val device = request.deviceConfiguration
        val items = Link.buttons(this).map { Triple("button", it, it) } + Link.automations(this).filter { it.enabled }.map { Triple("run", it.id, it.name) }
        val content: LayoutElementBuilders.LayoutElement = if (items.isEmpty())
            Text.Builder(this, "Open Autom8 on the phone to add automations").setTypography(Typography.TYPOGRAPHY_CAPTION1).setMaxLines(3).build()
        else LayoutElementBuilders.Column.Builder().apply {
            items.take(2).forEachIndexed { i, (key, value, name) ->
                if (i > 0) addContent(LayoutElementBuilders.Spacer.Builder().setHeight(DimensionBuilders.dp(6f)).build())
                addContent(CompactChip.Builder(this@QuickTile, if (name.length > 16) name.take(15).trimEnd() + "…" else name, open(key, value), device).setChipColors(ChipColors(0xFF24262E.toInt(), 0xFFFFFFFF.toInt())).build())
            }
        }.build()
        val layout = PrimaryLayout.Builder(device).setResponsiveContentInsetEnabled(true).setContent(content)
            .setPrimaryChipContent(CompactChip.Builder(this, "All", open("open", "1"), device).setChipColors(ChipColors(0xFF9FB8FF.toInt(), 0xFF101014.toInt())).build()).build()
        return Futures.immediateFuture(TileBuilders.Tile.Builder().setResourcesVersion("1").setFreshnessIntervalMillis(0).setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout)).build())
    }
    override fun onTileResourcesRequest(request: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(request.version.ifBlank { "1" }).build())
}
