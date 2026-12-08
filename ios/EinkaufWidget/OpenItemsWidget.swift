import SwiftUI
import WidgetKit

/// Home screen widget: open items and a scan button (SPEC §7).
/// Reads the count the app writes into the App Group; no network access.
struct OpenItemsEntry: TimelineEntry {
    let date: Date
    let openCount: Int
}

struct OpenItemsProvider: TimelineProvider {
    static let appGroup = "group.at.example.einkauf"

    func placeholder(in context: Context) -> OpenItemsEntry { OpenItemsEntry(date: Date(), openCount: 3) }

    func getSnapshot(in context: Context, completion: @escaping (OpenItemsEntry) -> Void) {
        completion(current())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<OpenItemsEntry>) -> Void) {
        // The app reloads the timeline on every change; this is only a fallback.
        completion(Timeline(entries: [current()], policy: .after(Date().addingTimeInterval(3600))))
    }

    private func current() -> OpenItemsEntry {
        OpenItemsEntry(date: Date(), openCount: UserDefaults(suiteName: Self.appGroup)?.integer(forKey: "openCount") ?? 0)
    }
}

struct OpenItemsView: View {
    let entry: OpenItemsEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if family == .accessoryCircular {
            // Lock screen: one tap opens the scanner (SPEC §10 Phase 6).
            ZStack {
                AccessoryWidgetBackground()
                VStack(spacing: 0) {
                    Image(systemName: "barcode.viewfinder").font(.title3)
                    Text("\(entry.openCount)").font(.caption2.bold())
                }
            }
            .widgetURL(URL(string: "einkauf://scan"))
            .accessibilityLabel(Text("widget_scan"))
            .modifier(WidgetBackground(padded: false))
        } else {
            home
        }
    }

    private var home: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("app_name").font(.caption).foregroundStyle(.secondary)
            Text("widget_open_items \(entry.openCount)")
                .font(.title2.bold())
                .minimumScaleFactor(0.6)
            Spacer(minLength: 0)
            Link(destination: URL(string: "einkauf://scan")!) {
                Label(String(localized: "widget_scan"), systemImage: "barcode.viewfinder")
                    .font(.footnote.weight(.semibold))
                    .padding(.vertical, 6)
                    .padding(.horizontal, 10)
                    .background(Color.accentColor, in: Capsule())
                    .foregroundStyle(.white)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        // systemSmall ignores `Link`: the whole widget opens the scanner (SPEC §7 Schnellstart).
        .widgetURL(URL(string: "einkauf://scan"))
        .modifier(WidgetBackground())
    }
}

/// iOS 17 requires a container background; iOS 16 uses padding.
private struct WidgetBackground: ViewModifier {
    var padded = true

    func body(content: Content) -> some View {
        if #available(iOS 17.0, *) {
            content.containerBackground(.fill.tertiary, for: .widget)
        } else if padded {
            content.padding()
        } else {
            content
        }
    }
}

@main
struct OpenItemsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "OpenItems", provider: OpenItemsProvider()) { entry in
            OpenItemsView(entry: entry)
        }
        .configurationDisplayName(Text("app_name"))
        .description(Text("widget_description"))
        .supportedFamilies([.systemSmall, .accessoryCircular])
    }
}
