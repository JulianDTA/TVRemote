import SwiftUI
import UIKit

// Escala según el ancho de pantalla (diseño base 411 pt, máximo 480).
private let uiScale: CGFloat = max(0.75, min(1.25, min(UIScreen.main.bounds.width, 480) / 411))
private func sc(_ v: CGFloat) -> CGFloat { v * uiScale }

struct ContentView: View {
    @StateObject private var tv = TvClient()
    @AppStorage("ip") private var ip = ""
    @AppStorage("mac") private var mac = ""
    @AppStorage("token") private var token = ""
    @State private var showSettings = false
    @Environment(\.scenePhase) private var phase

    var body: some View {
        ZStack {
            GlassBackground()
            ScrollView(showsIndicators: false) {
                VStack(spacing: sc(16)) {
                    header
                    topRow
                    appsPanel
                    navPanel
                    volumePanel
                    mediaPanel
                }
                .frame(maxWidth: 480)
                .padding(.horizontal, sc(18))
                .padding(.vertical, sc(16))
                .frame(maxWidth: .infinity)
            }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView(ip: $ip, mac: $mac) {
                token = ""
                tv.disconnect()
                connectIfPossible()
            }
        }
        .onAppear {
            tv.onToken = { UserDefaults.standard.set($0, forKey: "token") }
            if ip.isEmpty { showSettings = true } else { connectIfPossible() }
        }
        .onChange(of: phase) { p in if p == .active && !ip.isEmpty { connectIfPossible() } }
    }

    // MARK: acciones
    private func connectIfPossible() {
        guard !ip.isEmpty, !tv.connected else { return }
        tv.connect(ip: ip, token: token, secure: true)
    }

    private func run(_ block: @escaping () -> Void) {
        if ip.isEmpty { showSettings = true; return }
        tv.ensure(ip: ip, token: token, then: block)
    }

    private func press(_ key: String) {
        if key == "KEY_POWER" && !tv.connected { tv.wake(mac: mac) }
        run { tv.sendKey(key) }
    }

    private func open(_ app: String) { run { tv.launch(app) } }

    // MARK: secciones
    private var header: some View {
        HStack {
            Circle().fill(tv.connected ? Color.green : Color.red).frame(width: 10, height: 10)
            Text(ip.isEmpty ? "Configura la IP del TV (⚙)" : tv.status)
                .font(.system(size: sc(13)))
                .foregroundColor(.white.opacity(0.8))
                .lineLimit(2)
            Spacer()
            KeyButton(symbol: "gearshape", width: 44, height: 44) { showSettings = true }
        }
    }

    private var topRow: some View {
        HStack {
            Spacer()
            KeyButton(symbol: "power", tint: Color(red: 0.9, green: 0.28, blue: 0.3)) { press("KEY_POWER") }
            Spacer()
            KeyButton(text: "HDMI") { press("KEY_HDMI") }
            Spacer()
            KeyButton(symbol: "rectangle.portrait.and.arrow.right") { press("KEY_SOURCE") }
            Spacer()
            KeyButton(text: "GUIDE") { press("KEY_GUIDE") }
            Spacer()
        }
    }

    private var appsPanel: some View {
        VStack(spacing: sc(10)) {
            HStack(spacing: sc(10)) {
                AppTile(title: "NETFLIX", tint: Color(red: 0.9, green: 0.04, blue: 0.08)) { open("netflix") }
                AppTile(title: "YouTube", tint: Color(red: 1, green: 0.35, blue: 0.21)) { open("youtube") }
            }
            HStack(spacing: sc(10)) {
                AppTile(title: "Spotify", tint: Color(red: 0.11, green: 0.73, blue: 0.33)) { open("spotify") }
                AppTile(title: "Disney+", tint: Color(red: 0.18, green: 0.43, blue: 0.96)) { open("disney") }
            }
            AppTile(title: "HBO Max", tint: Color(red: 0.54, green: 0.3, blue: 1)) { open("hbo") }
        }
        .glassPanel()
    }

    private var navPanel: some View {
        VStack(spacing: sc(14)) {
            HStack {
                Spacer()
                KeyButton(text: "TOOLS", width: 88, height: 40, circle: false) { press("KEY_TOOLS") }
                Spacer()
                KeyButton(text: "INFO", width: 88, height: 40, circle: false) { press("KEY_INFO") }
                Spacer()
                KeyButton(text: "MENU", width: 88, height: 40, circle: false) { press("KEY_MENU") }
                Spacer()
            }
            ZStack {
                Circle().fill(.ultraThinMaterial)
                Circle().stroke(Color.white.opacity(0.25), lineWidth: 1)
                KeyButton(text: "OK", tint: Color(red: 0.61, green: 0.42, blue: 1), width: 92, height: 92, fontSize: 22) { press("KEY_ENTER") }
                VStack {
                    KeyButton(symbol: "triangle.fill", width: 64, height: 64, plain: true, repeatable: true) { press("KEY_UP") }
                    Spacer()
                    KeyButton(symbol: "triangle.fill", width: 64, height: 64, plain: true, repeatable: true, rotation: 180) { press("KEY_DOWN") }
                }
                .padding(.vertical, sc(10))
                HStack {
                    KeyButton(symbol: "triangle.fill", width: 64, height: 64, plain: true, repeatable: true, rotation: -90) { press("KEY_LEFT") }
                    Spacer()
                    KeyButton(symbol: "triangle.fill", width: 64, height: 64, plain: true, repeatable: true, rotation: 90) { press("KEY_RIGHT") }
                }
                .padding(.horizontal, sc(10))
            }
            .frame(width: sc(250), height: sc(250))
            HStack {
                Spacer()
                KeyButton(symbol: "arrow.uturn.backward", width: 54, height: 54) { press("KEY_RETURN") }
                Spacer()
                KeyButton(symbol: "house", width: 54, height: 54) { press("KEY_HOME") }
                Spacer()
                KeyButton(text: "EXIT", width: 54, height: 54) { press("KEY_EXIT") }
                Spacer()
            }
        }
        .glassPanel()
    }

    private var volumePanel: some View {
        HStack {
            Spacer()
            Rocker(label: "VOL", up: { press("KEY_VOLUP") }, down: { press("KEY_VOLDOWN") })
            Spacer()
            KeyButton(symbol: "speaker.slash.fill", width: 58, height: 58) { press("KEY_MUTE") }
            Spacer()
            Rocker(label: "CH", up: { press("KEY_CHUP") }, down: { press("KEY_CHDOWN") })
            Spacer()
        }
        .glassPanel()
    }

    private var mediaPanel: some View {
        HStack {
            Spacer()
            KeyButton(symbol: "backward.fill") { press("KEY_REWIND") }
            Spacer()
            KeyButton(symbol: "play.fill") { press("KEY_PLAY") }
            Spacer()
            KeyButton(symbol: "pause.fill") { press("KEY_PAUSE") }
            Spacer()
            KeyButton(symbol: "forward.fill") { press("KEY_FF") }
            Spacer()
        }
        .glassPanel()
    }
}

// MARK: - Componentes

struct GlassBackground: View {
    var body: some View {
        ZStack {
            LinearGradient(colors: [Color(red: 0.08, green: 0.07, blue: 0.17), Color(red: 0.16, green: 0.09, blue: 0.31)],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
            GeometryReader { g in
                Circle().fill(Color(red: 0.49, green: 0.3, blue: 1)).frame(width: g.size.width * 1.2)
                    .blur(radius: 70).opacity(0.6).position(x: g.size.width * 0.15, y: g.size.height * 0.12)
                Circle().fill(Color(red: 0.18, green: 0.43, blue: 0.96)).frame(width: g.size.width * 1.1)
                    .blur(radius: 70).opacity(0.55).position(x: g.size.width * 0.95, y: g.size.height * 0.45)
                Circle().fill(Color(red: 0.88, green: 0.25, blue: 0.54)).frame(width: g.size.width * 1.2)
                    .blur(radius: 70).opacity(0.5).position(x: g.size.width * 0.1, y: g.size.height * 0.88)
            }
        }
        .ignoresSafeArea()
    }
}

extension View {
    func glassPanel() -> some View {
        self.padding(sc(14))
            .background(
                ZStack {
                    RoundedRectangle(cornerRadius: sc(30), style: .continuous).fill(.ultraThinMaterial)
                    RoundedRectangle(cornerRadius: sc(30), style: .continuous).stroke(Color.white.opacity(0.22), lineWidth: 1)
                }
            )
    }
}

struct KeyButton: View {
    var symbol: String? = nil
    var text: String? = nil
    var tint: Color? = nil
    var width: CGFloat = 56
    var height: CGFloat = 56
    var circle: Bool = true
    var fontSize: CGFloat = 12
    var plain: Bool = false
    var repeatable: Bool = false
    var rotation: Double = 0
    let action: () -> Void

    @State private var down = false
    @State private var work: DispatchWorkItem?
    @State private var timer: Timer?

    private var gradient: LinearGradient {
        let base = tint ?? .white
        return LinearGradient(colors: [base.opacity(tint == nil ? 0.20 : 0.55), base.opacity(tint == nil ? 0.06 : 0.2)],
                              startPoint: .topLeading, endPoint: .bottomTrailing)
    }

    @ViewBuilder private var background: some View {
        if plain {
            Color.clear
        } else if circle {
            ZStack {
                Circle().fill(.ultraThinMaterial)
                Circle().fill(gradient)
                Circle().stroke(Color.white.opacity(0.3), lineWidth: 1)
            }
        } else {
            let shape = RoundedRectangle(cornerRadius: sc(height) / 2, style: .continuous)
            ZStack {
                shape.fill(.ultraThinMaterial)
                shape.fill(gradient)
                shape.stroke(Color.white.opacity(0.3), lineWidth: 1)
            }
        }
    }

    var body: some View {
        ZStack {
            background
            if let symbol = symbol {
                Image(systemName: symbol)
                    .font(.system(size: sc(plain ? 22 : 20), weight: .semibold))
                    .foregroundColor(.white)
                    .rotationEffect(.degrees(rotation))
            } else if let text = text {
                Text(text)
                    .font(.system(size: sc(fontSize), weight: .bold))
                    .foregroundColor(.white)
            }
        }
        .frame(width: sc(width), height: sc(height))
        .opacity(down ? 0.55 : 1)
        .contentShape(Rectangle())
        .onLongPressGesture(minimumDuration: 100000, maximumDistance: 40, pressing: { pressing in
            if pressing { begin() } else { end() }
        }, perform: {})
    }

    private func fire() {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        action()
    }

    private func begin() {
        guard !down else { return }
        down = true
        fire()
        if repeatable {
            let w = DispatchWorkItem {
                timer = Timer.scheduledTimer(withTimeInterval: 0.17, repeats: true) { _ in fire() }
            }
            work = w
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.45, execute: w)
        }
    }

    private func end() {
        down = false
        work?.cancel()
        work = nil
        timer?.invalidate()
        timer = nil
    }
}

struct AppTile: View {
    let title: String
    let tint: Color
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: sc(22), style: .continuous)
        ZStack {
            shape.fill(.ultraThinMaterial)
            shape.fill(LinearGradient(colors: [tint.opacity(0.55), tint.opacity(0.18)], startPoint: .topLeading, endPoint: .bottomTrailing))
            shape.stroke(Color.white.opacity(0.35), lineWidth: 1)
            Text(title)
                .font(.system(size: sc(16), weight: .bold))
                .foregroundColor(.white)
        }
        .frame(maxWidth: .infinity)
        .frame(height: sc(66))
        .contentShape(Rectangle())
        .onTapGesture {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            action()
        }
    }
}

struct Rocker: View {
    let label: String
    let up: () -> Void
    let down: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            KeyButton(symbol: "plus", width: 72, height: 66, plain: true, repeatable: true, action: up)
            Text(label)
                .font(.system(size: sc(13), weight: .bold))
                .foregroundColor(.white.opacity(0.8))
            KeyButton(symbol: "minus", width: 72, height: 66, plain: true, repeatable: true, action: down)
        }
        .frame(width: sc(72), height: sc(180))
        .background(
            ZStack {
                Capsule().fill(.ultraThinMaterial)
                Capsule().fill(LinearGradient(colors: [Color.white.opacity(0.2), Color.white.opacity(0.06)], startPoint: .topLeading, endPoint: .bottomTrailing))
                Capsule().stroke(Color.white.opacity(0.3), lineWidth: 1)
            }
        )
    }
}

struct SettingsView: View {
    @Binding var ip: String
    @Binding var mac: String
    let onSave: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationView {
            Form {
                Section(header: Text("TV"), footer: Text("La IP está en el TV: Ajustes → General → Red → Estado de la red → Configuración de IP. La primera vez el TV pedirá permiso: elige Permitir.")) {
                    TextField("IP del TV, ej. 192.168.100.50", text: $ip)
                        .keyboardType(.numbersAndPunctuation)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                    TextField("MAC del TV (opcional, para encender)", text: $mac)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                }
            }
            .navigationTitle("Ajustes del TV")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Guardar") {
                        ip = ip.trimmingCharacters(in: .whitespaces)
                        onSave()
                        dismiss()
                    }
                }
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancelar") { dismiss() }
                }
            }
        }
    }
}
