import EinkaufCore
import EinkaufData
import SwiftUI

@MainActor
final class UnknownProductsViewModel: ObservableObject {
    @Published private(set) var products: [UnknownProductInfo] = []
    @Published private(set) var loaded = false
    @Published var error: String?
    private let repo: ProductRepository

    init(env: AppEnvironment) {
        repo = env.products
    }

    func load() async {
        do {
            products = try await repo.unknown()
        } catch let error {
            self.error = ErrorText.text(error)
        }
        loaded = true
    }

    func name(_ ean: String, _ name: String, _ category: ItemCategory?) async {
        do {
            try await repo.name(ean: ean, name: name, category: category)
            products.removeAll { $0.ean == ean }
        } catch let error {
            self.error = ErrorText.text(error)
        }
    }
}

/// "Unbekannte Produkte benennen": names apply to the whole household (SPEC §4).
struct UnknownProductsView: View {
    @StateObject private var model: UnknownProductsViewModel
    @State private var naming: UnknownProductInfo?

    init(env: AppEnvironment) {
        _model = StateObject(wrappedValue: UnknownProductsViewModel(env: env))
    }

    var body: some View {
        List {
            if model.loaded && model.products.isEmpty {
                Text("unknown_empty").foregroundStyle(.secondary)
            }
            ForEach(model.products) { product in
                Button {
                    naming = product
                } label: {
                    VStack(alignment: .leading) {
                        Text(product.ean).monospacedDigit()
                        if product.isInstore { Text("unknown_instore").font(.footnote).foregroundStyle(.secondary) }
                    }
                }
            }
        }
        .navigationTitle(Text("unknown_title"))
        .task { await model.load() }
        .sheet(item: $naming) { product in NameProductSheet(product: product, model: model) }
        .errorAlert($model.error)
    }
}

private struct NameProductSheet: View {
    let product: UnknownProductInfo
    @ObservedObject var model: UnknownProductsViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var category: ItemCategory?

    var body: some View {
        NavigationStack {
            Form {
                TextField(String(localized: "unknown_name_hint \(product.ean)"), text: $name)
                Picker(selection: $category) {
                    Text(verbatim: "—").tag(ItemCategory?.none)
                    ForEach(ItemCategory.allCases, id: \.self) { Text($0.title).tag(ItemCategory?.some($0)) }
                } label: {
                    Text("field_category")
                }
            }
            .navigationTitle(Text(product.ean))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "action_cancel")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(String(localized: "action_save")) {
                        Task {
                            await model.name(product.ean, name, category)
                            dismiss()
                        }
                    }
                    .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}
