import Foundation
import Network

/// Cliente del protocolo remoto de Samsung Tizen (WebSocket).
final class TvClient: NSObject, ObservableObject, URLSessionDelegate, URLSessionTaskDelegate {
    @Published var status = "Sin conectar"
    @Published var connected = false

    var onToken: ((String) -> Void)?

    private var session: URLSession!
    private var task: URLSessionWebSocketTask?
    private var secure = true
    private var ip = ""
    private var token = ""
    private var pending: [() -> Void] = []
    private var installed: [(id: String, name: String)] = []

    override init() {
        super.init()
        session = URLSession(configuration: .default, delegate: self, delegateQueue: nil)
    }

    // MARK: conexión
    func ensure(ip: String, token: String, then block: @escaping () -> Void) {
        if connected {
            block()
        } else {
            pending.append(block)
            if task == nil { connect(ip: ip, token: token, secure: true) }
        }
    }

    func connect(ip: String, token: String, secure: Bool) {
        disconnect(keepPending: true)
        self.ip = ip
        self.token = token
        self.secure = secure
        let name = Data("Control Remoto".utf8).base64EncodedString()
        var query = "name=\(name)"
        if !token.isEmpty { query += "&token=\(token)" }
        let scheme = secure ? "wss" : "ws"
        let port = secure ? 8002 : 8001
        guard let url = URL(string: "\(scheme)://\(ip):\(port)/api/v2/channels/samsung.remote.control?\(query)") else { return }
        let t = session.webSocketTask(with: url)
        task = t
        t.resume()
        receive(t)
        setStatus("Conectando…", false)
    }

    func disconnect(keepPending: Bool = false) {
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        if !keepPending { pending.removeAll() }
        setStatus("Desconectado", false)
    }

    private func setStatus(_ s: String, _ ok: Bool) {
        DispatchQueue.main.async {
            self.status = s
            self.connected = ok
        }
    }

    // MARK: recepción
    private func receive(_ t: URLSessionWebSocketTask) {
        t.receive { [weak self] result in
            guard let self = self, t === self.task else { return }
            switch result {
            case .failure:
                self.task = nil
                if !self.connected && self.secure {
                    // TVs antiguos: puerto 8001 sin cifrar
                    self.connect(ip: self.ip, token: self.token, secure: false)
                } else {
                    self.setStatus("Desconectado. ¿TV encendido y en el mismo WiFi?", false)
                }
            case .success(let msg):
                switch msg {
                case .string(let text): self.handle(text)
                case .data(let d): if let text = String(data: d, encoding: .utf8) { self.handle(text) }
                @unknown default: break
                }
                self.receive(t)
            }
        }
    }

    private func handle(_ text: String) {
        guard let d = text.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
              let ev = obj["event"] as? String else { return }
        switch ev {
        case "ms.channel.connect":
            if let data = obj["data"] as? [String: Any] {
                let raw = data["token"]
                let tok = (raw as? String) ?? (raw as? NSNumber)?.stringValue
                if let tok = tok, !tok.isEmpty { token = tok; DispatchQueue.main.async { self.onToken?(tok) } }
            }
            setStatus(secure ? "Conectado · emparejado" : "Conectado · sin cifrar (sin token)", true)
            send(["method": "ms.channel.emit", "params": ["event": "ed.installedApp.get", "to": "host"]])
            let blocks = pending
            pending.removeAll()
            blocks.forEach { $0() }
        case "ms.channel.unauthorized":
            setStatus("El TV rechazó la conexión. Acepta el aviso en el TV.", false)
        case "ed.installedApp.get":
            var list: [[String: Any]] = []
            if let data = obj["data"] as? [String: Any], let arr = data["data"] as? [[String: Any]] { list = arr }
            else if let arr = obj["data"] as? [[String: Any]] { list = arr }
            installed = list.compactMap { a in
                guard let id = a["appId"] as? String else { return nil }
                return (id: id, name: (a["name"] as? String) ?? "")
            }
        default: break
        }
    }

    // MARK: envío
    private func send(_ json: [String: Any]) {
        guard let t = task,
              let d = try? JSONSerialization.data(withJSONObject: json),
              let s = String(data: d, encoding: .utf8) else { return }
        t.send(.string(s)) { _ in }
    }

    func sendKey(_ key: String) {
        send(["method": "ms.remote.control",
              "params": ["Cmd": "Click", "DataOfCmd": key, "Option": "false", "TypeOfRemote": "SendRemoteKey"]])
    }

    func launch(_ app: String) {
        send(["method": "ms.channel.emit",
              "params": ["event": "ed.apps.launch", "to": "host",
                         "data": ["appId": resolve(app), "action_type": "DEEP_LINK"]]])
    }

    private func resolve(_ key: String) -> String {
        let table: [String: (pattern: String, ids: [String])] = [
            "netflix": ("^netflix$", ["3201907018807", "11101200001"]),
            "youtube": ("^youtube$", ["9Ur5IzDKqV.TizenYouTube", "111299001912"]),
            "spotify": ("^spotify", ["3201606009684"]),
            "disney": ("^disney", ["3201901017640"]),
            "hbo": ("^(hbo ?max|max|hbo)$", ["3202301029760"]),
        ]
        guard let e = table[key] else { return "" }
        if let re = try? NSRegularExpression(pattern: e.pattern, options: .caseInsensitive) {
            for a in installed {
                let n = a.name.trimmingCharacters(in: .whitespaces)
                if re.firstMatch(in: n, range: NSRange(n.startIndex..., in: n)) != nil { return a.id }
            }
        }
        return e.ids[0]
    }

    // MARK: encender (Wake on LAN)
    func wake(mac: String) {
        let hex = mac.filter { $0.isHexDigit }
        guard hex.count == 12 else { return }
        var m: [UInt8] = []
        var i = hex.startIndex
        while i < hex.endIndex {
            let j = hex.index(i, offsetBy: 2)
            if let b = UInt8(hex[i..<j], radix: 16) { m.append(b) }
            i = j
        }
        var pkt = [UInt8](repeating: 0xFF, count: 6)
        for _ in 0..<16 { pkt += m }
        let c = NWConnection(host: "255.255.255.255", port: 9, using: .udp)
        c.start(queue: .global())
        c.send(content: Data(pkt), completion: .contentProcessed { _ in c.cancel() })
    }

    // MARK: certificado autofirmado del TV
    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        if challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
           let trust = challenge.protectionSpace.serverTrust {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            completionHandler(.performDefaultHandling, nil)
        }
    }
}
