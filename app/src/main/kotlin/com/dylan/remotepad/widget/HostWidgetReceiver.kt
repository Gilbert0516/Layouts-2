package com.dylan.remotepad.widget

import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/** 主機捷徑小工具的系統入口（manifest 登記，metadata 在 res/xml/host_widget_info.xml）。 */
class HostWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HostWidget()
}
