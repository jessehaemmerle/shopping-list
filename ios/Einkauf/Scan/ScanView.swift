import AVFoundation
import EinkaufData
import SwiftUI

struct ScanView: View {
    @StateObject private var model: ScanViewModel
    private let sources: any BarcodeSourceFactory
    @State private var permission: AVAuthorizationStatus = .notDetermined
    @State private var manualOpen = false
    @State private var manualInput = ""
    /// The camera only runs while the tab is on screen.
    @State private var visible = false
    @Environment(\.openURL) private var openURL

    init(env: AppEnvironment) {
        _model = StateObject(wrappedValue: ScanViewModel(env: env))
        sources = env.barcodeSources
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                camera
                    .overlay(alignment: .bottom) { banner }
                controls
            }
            .navigationTitle(Text("tab_scan"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { toolbar }
            .alert(Text("scan_manual"), isPresented: $manualOpen) {
                TextField(String(localized: "scan_manual_hint"), text: $manualInput)
                    .keyboardType(.numberPad)
                Button(String(localized: "action_cancel"), role: .cancel) { manualInput = "" }
                Button(String(localized: "list_add_submit")) {
                    if model.onManualEntry(manualInput) { manualInput = "" }
                }
            } message: {
                (model.manualError ? Text("scan_manual_invalid") : Text("scan_manual_hint"))
            }
        }
        .onAppear {
            permission = sources.needsCameraPermission ? AVCaptureDevice.authorizationStatus(for: .video) : .authorized
            visible = true
            model.start()
        }
        .onDisappear {
            visible = false
            model.torch = false
            model.stop()
        }
    }

    // MARK: Camera

    @ViewBuilder private var camera: some View {
        switch permission {
        case .authorized:
            if model.cameraUnavailable {
                message("scan_camera_unavailable")
            } else if !visible {
                Color.black
            } else {
                sources.viewfinder(
                    target: .products,
                    torch: model.torch,
                    onDetect: { model.onDetected($0) },
                    onUnavailable: { model.markCameraUnavailable() }
                )
                .overlay { focusFrame }
                .accessibilityElement(children: .contain)
            }
        case .notDetermined:
            VStack(spacing: 16) {
                Image(systemName: "barcode.viewfinder").font(.system(size: 56)).accessibilityHidden(true)
                Text("camera_permission_title").font(.title2.bold())
                Text("camera_permission_text").multilineTextAlignment(.center)
                Button(String(localized: "camera_permission_allow")) {
                    Task {
                        _ = await AVCaptureDevice.requestAccess(for: .video)
                        permission = AVCaptureDevice.authorizationStatus(for: .video)
                    }
                }
                .buttonStyle(.borderedProminent)
            }
            .padding(24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        default:
            VStack(spacing: 16) {
                Text("camera_permission_denied").multilineTextAlignment(.center)
                Button(String(localized: "open_system_settings")) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }
            }
            .padding(24)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    private func message(_ key: LocalizedStringKey) -> some View {
        Text(key).padding(24).frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var focusFrame: some View {
        VStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 12)
                .strokeBorder(.white, lineWidth: 3)
                .frame(width: 260, height: 150)
            Text("scan_frame_hint")
                .font(.footnote)
                .foregroundStyle(.white)
                .padding(.horizontal, 8)
                .background(.black.opacity(0.5), in: Capsule())
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    // MARK: Banner

    @ViewBuilder private var banner: some View {
        if let banner = model.banner {
            HStack(spacing: 12) {
                Text(BannerText.text(banner.content))
                    .font(.headline)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("scan_banner")
                if banner.undoable {
                    Button(String(localized: "banner_undo")) { model.undo() }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("scan_undo")
                }
            }
            .padding(16)
            .frame(minHeight: 56)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 14))
            .padding(12)
            .onTapGesture { model.dismissBanner() }
            .transition(.move(edge: .bottom).combined(with: .opacity))
            .animation(.easeOut(duration: 0.2), value: model.banner)
        }
    }

    // MARK: Controls

    private var controls: some View {
        VStack(spacing: 12) {
            Picker(selection: $model.addMode) {
                Text("scan_mode_add").tag(true)
                Text("scan_mode_remove").tag(false)
            } label: {
                EmptyView()
            }
            .pickerStyle(.segmented)

            HStack {
                Stepper(value: Binding(get: { model.quantity }, set: { model.setQuantity($0) }), in: 1 ... 99) {
                    Text("scan_quantity \(model.quantity)")
                }
            }

            HStack {
                Button {
                    manualOpen = true
                } label: {
                    Label(String(localized: "scan_manual"), systemImage: "keyboard")
                }
                Spacer()
                if model.pendingCount > 0 {
                    Text("pending_scans \(model.pendingCount)")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(16)
    }

    @ToolbarContentBuilder private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .navigationBarLeading) {
            if model.lists.count > 1 {
                Menu {
                    ForEach(model.lists) { list in
                        Button {
                            model.selectList(list.id)
                        } label: {
                            if list.id == model.selectedListId {
                                Label(list.name, systemImage: "checkmark")
                            } else {
                                Text(list.name)
                            }
                        }
                    }
                } label: {
                    Text("scan_list \(model.lists.first { $0.id == model.selectedListId }?.name ?? "")")
                }
                .accessibilityLabel(Text("scan_choose_list"))
            }
        }
        ToolbarItem(placement: .navigationBarTrailing) {
            if permission == .authorized, sources.hasTorch() {
                Button {
                    model.torch.toggle()
                } label: {
                    Image(systemName: model.torch ? "flashlight.on.fill" : "flashlight.off.fill")
                }
                .accessibilityLabel((model.torch ? Text("scan_torch_off") : Text("scan_torch_on")))
            }
        }
    }
}
