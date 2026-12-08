import EinkaufCore
import EinkaufData
import SwiftUI

struct ListView: View {
    @StateObject private var model: ListViewModel
    private let env: AppEnvironment
    @State private var adding = false
    @State private var editing: CachedItem?
    @State private var shoppingMode = false

    init(env: AppEnvironment) {
        self.env = env
        _model = StateObject(wrappedValue: ListViewModel(env: env))
    }

    var body: some View {
        NavigationStack {
            List {
                if model.offline {
                    Label(String(localized: "list_offline"), systemImage: "wifi.slash")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                if model.open.isEmpty && model.checked.isEmpty {
                    Text("list_empty").foregroundStyle(.secondary)
                }
                ForEach(model.open, id: \.category) { group in
                    Section(group.category.title) {
                        ForEach(group.items) { item in row(item) }
                    }
                }
                if !model.checked.isEmpty {
                    Section(String(localized: "list_checked")) {
                        ForEach(model.checked) { item in row(item) }
                        Button(String(localized: "list_clear_checked"), role: .destructive) { model.clearChecked() }
                    }
                }
                Section {
                    NavigationLink(String(localized: "list_unknown_products")) {
                        UnknownProductsView(env: env)
                    }
                }
            }
            .refreshable { await model.refresh() }
            .navigationTitle(model.selectedListName.isEmpty ? String(localized: "tab_list") : model.selectedListName)
            .toolbar {
                ToolbarItem(placement: .navigationBarLeading) {
                    if model.lists.count > 1 {
                        Menu {
                            ForEach(model.lists) { list in
                                Button(list.name) { model.select(list.id) }
                            }
                        } label: {
                            Image(systemName: "list.bullet")
                        }
                        .accessibilityLabel(Text("scan_choose_list"))
                    }
                }
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    Button {
                        shoppingMode = true
                    } label: {
                        Image(systemName: "cart")
                    }
                    .accessibilityLabel(Text("list_shopping_mode"))
                    Button {
                        adding = true
                    } label: {
                        Image(systemName: "plus")
                    }
                    .accessibilityLabel(Text("list_add"))
                }
            }
            .sheet(isPresented: $adding) { AddItemSheet(model: model) }
            .sheet(item: $editing) { item in EditItemSheet(item: item, model: model) }
            .fullScreenCover(isPresented: $shoppingMode) { ShoppingModeView(model: model) }
            .errorAlert($model.error)
        }
        .onAppear { model.start() }
        .onDisappear { model.stop() }
    }

    private func row(_ item: CachedItem) -> some View {
        let checked = item.status == .checked
        return Button {
            model.toggle(item)
        } label: {
            HStack(spacing: 12) {
                Image(systemName: checked ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(checked ? Color.secondary : Color.accentColor)
                    .font(.title3)
                Text(item.name)
                    .strikethrough(checked)
                    .foregroundStyle(checked ? .secondary : .primary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if item.quantity > 1 {
                    Text("\(item.quantity)×").monospacedDigit().foregroundStyle(.secondary)
                }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("list_item_quantity \(item.name) \(item.quantity)"))
        .accessibilityHint((checked ? Text("list_item_uncheck \(item.name)") : Text("list_item_check \(item.name)")))
        .swipeActions(edge: .trailing) {
            Button(String(localized: "action_delete"), role: .destructive) { model.delete(item) }
        }
        .swipeActions(edge: .leading) {
            Button((checked ? String(localized: "list_item_uncheck \(item.name)") : String(localized: "list_item_check \(item.name)"))) { model.toggle(item) }
                .tint(.green)
        }
        .contextMenu {
            Button(String(localized: "action_rename")) { editing = item }
            Button(String(localized: "action_delete"), role: .destructive) { model.delete(item) }
        }
        .accessibilityAction(named: Text("action_rename")) { editing = item }
        .accessibilityAction(named: Text("action_delete")) { model.delete(item) }
    }
}

private struct AddItemSheet: View {
    @ObservedObject var model: ListViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var quantity = 1
    @State private var category: ItemCategory?

    var body: some View {
        NavigationStack {
            Form {
                TextField(String(localized: "list_add_name"), text: $name)
                    .onChange(of: name) { model.query($0) }
                if !model.suggestions.isEmpty {
                    Section {
                        ForEach(model.suggestions) { s in
                            Button(s.name) {
                                name = s.name
                                category = s.category
                            }
                        }
                    }
                }
                Stepper(value: $quantity, in: 1 ... 999) { Text("scan_quantity \(quantity)") }
                Picker(selection: $category) {
                    Text("—").tag(ItemCategory?.none)
                    ForEach(ItemCategory.allCases, id: \.self) { Text($0.title).tag(ItemCategory?.some($0)) }
                } label: {
                    Text("field_category")
                }
            }
            .navigationTitle(Text("list_add"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "action_cancel")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(String(localized: "list_add_submit")) {
                        model.add(name: name, quantity: quantity, category: category)
                        dismiss()
                    }
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }
}

private struct EditItemSheet: View {
    let item: CachedItem
    @ObservedObject var model: ListViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var quantity = 1

    var body: some View {
        NavigationStack {
            Form {
                TextField(String(localized: "list_add_name"), text: $name)
                Stepper(value: $quantity, in: 1 ... 999) { Text("scan_quantity \(quantity)") }
            }
            .navigationTitle(Text("action_rename"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "action_cancel")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(String(localized: "action_save")) {
                        if name != item.name { model.rename(item, name) }
                        if quantity != item.quantity { model.setQuantity(item, quantity) }
                        dismiss()
                    }
                }
            }
        }
        .onAppear {
            name = item.name
            quantity = item.quantity
        }
        .presentationDetents([.medium])
    }
}
