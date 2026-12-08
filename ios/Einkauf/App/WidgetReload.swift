import WidgetKit

enum WidgetReload {
    static func reload() {
        WidgetCenter.shared.reloadTimelines(ofKind: "OpenItems")
    }
}
