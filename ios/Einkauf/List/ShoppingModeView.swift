import EinkaufData
import SwiftUI

/// Large rows in shop order, checked items at the bottom, display stays on (SPEC §7).
struct ShoppingModeView: View {
    @ObservedObject var model: ListViewModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(model.shopping) { item in
                let checked = item.status == .checked
                Button {
                    model.toggle(item)
                } label: {
                    HStack(spacing: 16) {
                        Image(systemName: checked ? "checkmark.circle.fill" : "circle")
                            .font(.title)
                            .foregroundStyle(checked ? Color.secondary : Color.accentColor)
                        VStack(alignment: .leading) {
                            Text(item.name).font(.title3.weight(.semibold)).strikethrough(checked)
                            Text(item.category.title).font(.footnote).foregroundStyle(.secondary)
                        }
                        Spacer()
                        if item.quantity > 1 { Text(verbatim: "\(item.quantity)×").font(.title3).monospacedDigit() }
                    }
                    .frame(minHeight: 72)
                    .contentShape(Rectangle())
                    .opacity(checked ? 0.5 : 1)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("list_item_quantity \(item.name) \(item.quantity)"))
                .accessibilityHint((checked ? Text("list_item_uncheck \(item.name)") : Text("list_item_check \(item.name)")))
            }
            .listStyle(.plain)
            .navigationTitle(Text("list_shopping_mode"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(String(localized: "list_shopping_mode_exit")) { dismiss() }
                }
            }
        }
        .onAppear { UIApplication.shared.isIdleTimerDisabled = true }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }
}
