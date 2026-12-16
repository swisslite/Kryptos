import SwiftUI
import UIKit

enum HowToAssets {
    static let language: String = {
        let code = (Bundle.main.preferredLocalizations.first ?? "en").lowercased()
        return ["ru", "es"].first { code.hasPrefix($0) } ?? "en"
    }()

    static func image(prefix: String, step: Int) -> UIImage? {
        let name = "\(prefix)-\(language)-\(step)"
        let url = Bundle.main.url(forResource: name, withExtension: "webp")
            ?? Bundle.main.url(forResource: name, withExtension: "webp", subdirectory: "HowTo")
        guard let url else { return nil }
        return UIImage(contentsOfFile: url.path)
    }
}

@MainActor
final class ShotPreview: ObservableObject {
    struct Shot: Equatable {
        let key: String
        let image: UIImage
        let source: CGRect
        let blend: Bool
    }

    static let motion = Animation.spring(duration: 0.25, bounce: 0)

    @Published private(set) var shot: Shot?
    @Published private(set) var progress: CGFloat = 0
    private var expanded = false
    private var closing = false

    func open(_ image: UIImage, key: String, from source: CGRect, within window: CGRect) {
        guard shot == nil, source.width > 0, source.height > 0 else { return }
        let blend = !window.isEmpty && !window.contains(source)
        shot = Shot(key: key, image: image, source: source, blend: blend)
    }

    func expand() {
        guard shot != nil, !closing, !expanded else { return }
        expanded = true
        withAnimation(Self.motion) { progress = 1 }
    }

    func close() {
        guard shot != nil, !closing else { return }
        guard expanded else {
            shot = nil
            return
        }
        closing = true
        expanded = false
        withAnimation(Self.motion, completionCriteria: .removed) {
            progress = 0
        } completion: { [weak self] in
            self?.shot = nil
            self?.closing = false
        }
    }

    func hides(_ key: String) -> Bool {
        shot?.key == key && shot?.blend == false
    }

    func blend(for key: String) -> CGFloat {
        shot?.key == key && shot?.blend == true ? progress : 0
    }
}

private let shotBlend: CGFloat = 0.005

private struct ShotHandoff: ViewModifier, Animatable {
    var progress: CGFloat

    nonisolated var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        content.opacity(1 - min(progress / shotBlend, 1))
    }
}

private struct ShotStage: View, Animatable {
    var progress: CGFloat
    let image: UIImage
    let source: CGRect
    let target: CGRect
    let blend: Bool

    nonisolated var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        let ratio = target.width / source.width
        let shape = RoundedRectangle(cornerRadius: 14 * ratio, style: .continuous)
        let width = source.width + (target.width - source.width) * progress
        ZStack(alignment: .topLeading) {
            Color.black.opacity(0.45 * progress)
            Image(uiImage: image)
                .resizable()
                .frame(width: target.width, height: target.height)
                .clipShape(shape)
                .overlay(shape.strokeBorder(KTheme.hairline, lineWidth: ratio))
                .shadow(color: .black.opacity(0.14), radius: 10 * ratio, y: 4 * ratio)
                .scaleEffect(width / target.width, anchor: .topLeading)
                .offset(x: source.minX + (target.minX - source.minX) * progress,
                        y: source.minY + (target.minY - source.minY) * progress)
                .opacity(blend ? min(progress / shotBlend, 1) : 1)
        }
    }
}

struct ShotPreviewLayer: View {
    @ObservedObject var preview: ShotPreview

    var body: some View {
        GeometryReader { safe in
            let bounds = safe.frame(in: .global)
            GeometryReader { full in
                if let shot = preview.shot {
                    let origin = full.frame(in: .global).origin
                    ShotStage(progress: preview.progress,
                              image: shot.image,
                              source: shot.source.offsetBy(dx: -origin.x, dy: -origin.y),
                              target: Self.fit(shot.image.size, in: bounds.insetBy(dx: 20, dy: 20))
                                  .offsetBy(dx: -origin.x, dy: -origin.y),
                              blend: shot.blend)
                        .contentShape(Rectangle())
                        .onTapGesture { preview.close() }
                        .accessibilityAction(.escape) { preview.close() }
                        .onAppear { preview.expand() }
                }
            }
            .ignoresSafeArea()
        }
        .environment(\.layoutDirection, .leftToRight)
        .allowsHitTesting(preview.shot != nil)
    }

    private static func fit(_ size: CGSize, in area: CGRect) -> CGRect {
        let scale = min(area.width / size.width, area.height / size.height)
        let fitted = CGSize(width: size.width * scale, height: size.height * scale)
        return CGRect(x: area.midX - fitted.width / 2, y: area.midY - fitted.height / 2,
                      width: fitted.width, height: fitted.height)
    }
}

private final class ShotFrames {
    var rects: [String: CGRect] = [:]
    var window: CGRect = .zero
}

private struct HowToStep {
    let title: LocalizedStringKey
    let text: LocalizedStringKey
}

@MainActor
private let howToSteps: [HowToStep] = [
    HowToStep(title: "Open your key",
              text: "On the “Chats” tab, tap the QR code icon at the top left. The “My key” window will open. This key can be shared; it is public."),
    HowToStep(title: "Give the key to your contact",
              text: "In the window that opens, copy the key and send it to your contact. This key can be sent through any communication channel. You can also have your QR code scanned. Your contact must also copy their own key on their end and send it to you. In the end, you and your contact must exchange this key."),
    HowToStep(title: "Open Add contact",
              text: "Now that you have sent your key to your contact and your contact has sent you their key, copy your contact's key, go back to “Chats”, tap “…” at the top right and, in the drop-down menu, tap “Add contact”."),
    HowToStep(title: "Add their key",
              text: "Type a name, paste the key you received from your contact and tap “Add contact”. Your contact must do the same on their side, but with your key that you sent them. You can also scan your contact's QR code here."),
]

@MainActor
private let howToSetupSteps: [HowToStep] = [
    HowToStep(title: "Open the keyboard settings",
              text: "In Kryptos open Settings — Keyboard."),
    HowToStep(title: "Turn on auto-decrypt",
              text: "Leave “Auto-decrypt clipboard in keyboard” switched on. When you copy an encrypted message, it will be automatically decrypted in the Kryptos keyboard."),
    HowToStep(title: "Open the iOS keyboard settings",
              text: "Open the iOS system settings, go to the “Apps” section and find Kryptos in the list, then open the “Keyboards” section. Below, you can also allow pasting from other apps, so that Kryptos does not keep asking for permission to access the clipboard for automatic decryption."),
    HowToStep(title: "Enable the keyboard and Full Access",
              text: "Turn on the switches as shown in the screenshot. After that, you will be able to use the Kryptos keyboard."),
]

@MainActor
private let howToTopics: [HowToStep] = [
    HowToStep(title: "Sending and receiving",
              text: "Exchange your keys with the person. Open the chat with the contact, type a message and send it. Kryptos will encrypt the text and copy it to the clipboard. Paste the ciphertext into the messenger. To read the reply, copy the ciphertext and go back to Kryptos or open the keyboard. The app will recognise the ciphertext on the clipboard and decrypt it. Or, if enabled, you can encrypt a message in the keyboard while you are in the messenger."),
    HowToStep(title: "The Kryptos keyboard",
              text: "After the keyboard is set up (see “Kryptos in other apps”), you can encrypt messages in the messenger. Enter the text and tap the lock icon. The ciphertext will remain in the input field. Copy an incoming encrypted message, and the keyboard will decrypt it, showing the decrypted text in the keyboard window."),
    HowToStep(title: "Password mode",
              text: "If you do not want to exchange keys or need to quickly pass a message to several people, use a shared password that you have agreed on with your contacts. On the “Password” tab, enter the password and the text. Kryptos will encrypt the text, and anyone will be able to decrypt it with the same password. Security depends on the complexity of the password and the way it is passed on. Anyone who knows the password can decrypt the message."),
    HowToStep(title: "PGP",
              text: "The “PGP” tab is intended for correspondence with OpenPGP users. It uses separate keys and a list of recipients. Not linked to chats."),
    HowToStep(title: "Hiding a message in a photo",
              text: "On the “Photo” tab, choose a photo, set a password and enter the text. The message will be encrypted and embedded in the pixels of the image. Send the resulting file as a file/document. If you send it as a regular photo, the messenger will compress the image and the hidden data will be damaged."),
]

@MainActor
private let howToNotes: [LocalizedStringKey] = [
    "The first message to a new contact will be very long because of the post-quantum handshake. When your contact decrypts this message and replies to you, messages will become short.",
    "Because of forward secrecy, an encrypted message is decrypted only once. After the decrypted message is deleted or auto-deleted, it cannot be decrypted again.",
    "Your keys live on this device only. Before you change phones, make a key backup in Settings.",
    "The app works without using the network. All features work locally on your device.",
]

private struct HowToWalkthrough: View {
    let title: LocalizedStringKey
    let intro: LocalizedStringKey
    let steps: [HowToStep]
    let assetPrefix: String

    @EnvironmentObject private var preview: ShotPreview
    @State private var shots: [Int: UIImage] = [:]
    @State private var shotFrames = ShotFrames()

    var body: some View {
        List {
            Section {
                Text(intro).font(.callout).foregroundStyle(.secondary)
            }

            ForEach(Array(steps.enumerated()), id: \.offset) { index, step in
                Section {
                    VStack(alignment: .leading, spacing: 5) {
                        Text(step.title).font(.headline).foregroundStyle(.primary)
                        Text(step.text).font(.callout).foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 3)

                    if let shot = shots[index + 1] {
                        let key = "\(assetPrefix)-\(index + 1)"
                        Image(uiImage: shot)
                            .resizable()
                            .scaledToFit()
                            .frame(maxHeight: 340)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous)
                                .strokeBorder(KTheme.hairline, lineWidth: 1))
                            .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { shotFrames.rects[key] = $0 }
                            .shadow(color: .black.opacity(0.14), radius: 10, y: 4)
                            .opacity(preview.hides(key) ? 0 : 1)
                            .modifier(ShotHandoff(progress: preview.blend(for: key)))
                            .onTapGesture {
                                if let source = shotFrames.rects[key] {
                                    preview.open(shot, key: key, from: source, within: shotFrames.window)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .center)
                            .listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 16, trailing: 16))
                            .accessibilityHidden(true)
                    }
                } header: {
                    Text("Step \(index + 1)")
                }
            }
        }
        .onGeometryChange(for: CGRect.self) { proxy in
            let frame = proxy.frame(in: .global)
            let insets = proxy.safeAreaInsets
            return CGRect(x: frame.minX + insets.leading, y: frame.minY + insets.top,
                          width: frame.width - insets.leading - insets.trailing,
                          height: frame.height - insets.top - insets.bottom)
        } action: { shotFrames.window = $0 }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            guard shots.isEmpty else { return }
            var loaded: [Int: UIImage] = [:]
            for step in 1 ... steps.count {
                if let image = HowToAssets.image(prefix: assetPrefix, step: step) { loaded[step] = image }
            }
            shots = loaded
        }
    }
}

private struct TitleWithNote: View {
    let title: String
    let head: String

    var body: some View {
        let note = title.hasPrefix(head) ? title.dropFirst(head.count).trimmingCharacters(in: .whitespaces) : ""
        if note.isEmpty {
            Text(verbatim: title)
        } else {
            ViewThatFits(in: .horizontal) {
                Text(verbatim: title).lineLimit(1)
                VStack(alignment: .leading, spacing: 0) {
                    Text(verbatim: head)
                    Text(verbatim: note)
                }
            }
        }
    }
}

struct HowToView: View {
    var body: some View {
        List {
            Section {
                Text("Kryptos lets you carry on confidential correspondence over any communication channel: in messengers and via SMS. You can encrypt messages with the keyboard in the messenger. (To do this, you need to turn on the Kryptos keyboard).")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }

            Section {
                NavigationLink {
                    HowToWalkthrough(title: "Key exchange",
                                     intro: "The following steps need to be done once to start a conversation with your contact. If you want to start conversations with other contacts, you will need to repeat these steps to exchange keys with each other.",
                                     steps: howToSteps,
                                     assetPrefix: "howto")
                } label: {
                    TitleWithNote(title: String(localized: "Key exchange (start a conversation)"),
                                  head: String(localized: "Key exchange"))
                }
                NavigationLink {
                    HowToWalkthrough(title: "Kryptos in other apps",
                                     intro: "The Kryptos keyboard lets you encrypt and decrypt a message without leaving the messenger you are in. The following steps show how to turn on the Kryptos keyboard. You only need to turn it on once.",
                                     steps: howToSetupSteps,
                                     assetPrefix: "howto-setup")
                } label: {
                    TitleWithNote(title: String(localized: "Kryptos in other apps (setup)"),
                                  head: String(localized: "Kryptos in other apps"))
                }
            }

            ForEach(Array(howToTopics.enumerated()), id: \.offset) { _, topic in
                Section {
                    Text(topic.text).font(.callout).foregroundStyle(.secondary)
                } header: {
                    Text(topic.title)
                }
            }

            Section {
                ForEach(Array(howToNotes.enumerated()), id: \.offset) { _, note in
                    Label { Text(note).font(.callout).foregroundStyle(.secondary) } icon: {
                        Image(systemName: "checkmark.circle.fill").foregroundStyle(KTheme.accent)
                    }
                }
            } header: {
                Text("Good to know")
            }
        }
        .navigationTitle("How to use")
        .navigationBarTitleDisplayMode(.inline)
    }
}

@MainActor
private let faqItems: [HowToStep] = [
    HowToStep(title: "Does my contact need Kryptos too?",
              text: "Yes — nothing but Kryptos can decrypt the message. Which phone each of you carries does not matter though: the iPhone and Android versions are fully compatible, and keys and messages work in both directions."),
    HowToStep(title: "Does it need an internet connection?",
              text: "No. Kryptos has no servers and no accounts, and it never opens a network connection. Encryption happens entirely on the device, and delivery is handled by whatever messenger you already use."),
    HowToStep(title: "Can the messenger read my messages?",
              text: "No — it only ever gets text that is already encrypted. It does still see that you sent something, to whom, and roughly how much. That is metadata, and Kryptos does not hide it; you can at least mask the length in Settings — Privacy."),
    HowToStep(title: "Can I send a photo or a file through Kryptos?",
              text: "Yes, Kryptos encrypts text and files; file encryption is turned on in Settings."),
    HowToStep(title: "Why is the first message so long?",
              text: "It carries the post-quantum handshake (PQXDH with Kyber), which is about two kilobytes. It is sent once; as soon as your contact replies, messages become many times shorter."),
    HowToStep(title: "Is the post-quantum protection on every message?",
              text: "Yes. Kryptos is built on libsignal, where the SPQR post-quantum ratchet has been permanently on since version 0.83.0: the key of every message is derived with post-quantum material, not just the handshake. There is no switch for it, in Kryptos or in the library itself."),
    HowToStep(title: "What does “Mask message length” do?",
              text: "The length of the ciphertext normally follows the length of your text, so it still shows whether you answered in one word or wrote a page. With this on, Kryptos pads every message with random bytes up to the next size on a fixed ladder — 64 bytes, 128, 256 and so on — so texts of different lengths come out the same size. It covers Chats and Password mode, including messages hidden in ordinary text; photos and PGP are not affected. Your contact strips the padding automatically, whatever their own setting is. The price is a longer message, sometimes close to twice as long, which is why it is off by default."),
    HowToStep(title: "What is “Input field in the keyboard” for?",
              text: "Normally you type into the messenger's own input field, so it sees every letter before anything is encrypted — and most messengers save what you typed as a draft. Switch this field on and you type inside the Kryptos keyboard instead: the messenger receives nothing at all until you tap the lock, and then it gets only the finished ciphertext. What you are typing stays inside the keyboard, is never written to storage, and disappears with the rest of your data when you erase it. The separate “Field button on the keyboard” setting puts a button next to the lock so you can turn the field on without opening Settings."),
    HowToStep(title: "Why will a message not decrypt a second time?",
              text: "That is not a fault but forward secrecy: the key for each message is destroyed the moment it is read, so old correspondence cannot be recovered even by someone who takes your phone. Messages you have already opened remain in the chat history."),
    HowToStep(title: "It says it could not decrypt. What now?",
              text: "Usually the wrong contact or the wrong profile is selected. If every new message from one person fails, the session has gone out of sync: send them your key again and have them add you a second time."),
    HowToStep(title: "What do disappearing messages actually do?",
              text: "They erase the conversation inside Kryptos after the time you pick — on your device, and on your contact's if they set the same thing themselves. What they cannot touch is the ciphertext already sitting in the messenger: only the messenger itself can remove that."),
    HowToStep(title: "What is the safety number for?",
              text: "It is a fingerprint of the key. Compare it with your contact over some other channel — read it out loud, for instance. If the numbers match, there is definitely nobody in the middle."),
    HowToStep(title: "Can I use one key on two phones?",
              text: "No. A conversation runs from one device: its key chain cannot advance in two places at once. Move your keys to the new phone with a key backup and then use only that phone."),
    HowToStep(title: "What happens if I delete the app or lose my phone?",
              text: "The keys live on the device and nowhere else, so deleting the app destroys them for good and there is nothing left to decrypt with. The only insurance is to make a key backup in Settings beforehand. The flip side of the same property: whoever finds the phone gets nothing either."),
    HowToStep(title: "Does the key backup restore my messages?",
              text: "Only if “Back up chats” was on when the file was made. Otherwise the file carries only your keys, your contacts and your PGP keys."),
    HowToStep(title: "I hid a message in a photo and it will not open",
              text: "The photo has to be sent as a file (a document). Sent as an ordinary picture it is recompressed by the messenger, and recompression destroys the hidden data."),
    HowToStep(title: "Why does the app ask for the camera?",
              text: "Only to scan a contact key from a QR code. The camera is used nowhere else, and refusing access breaks nothing — you can always paste the key as text instead."),
    HowToStep(title: "Do my keys and messages end up in the phone's cloud backup?",
              text: "No. The keys sit in the Keychain marked as this-device-only, so they are not saved into an iCloud or computer backup. Everything else is encrypted with exactly those keys, so even if a copy of it were backed up it would be unreadable anywhere else."),
    HowToStep(title: "What is the panic password?",
              text: "It is a second password for the lock screen. Type it instead of your normal passcode and the app silently and irreversibly destroys every key, message and setting, then opens as if it had just been installed. You set it up in Settings — Privacy."),
    HowToStep(title: "I forgot the password to my key backup",
              text: "There is no way to recover it. The file is encrypted with that password and Kryptos keeps no copy of it anywhere. Make a fresh backup with a password you will not forget."),
    HowToStep(title: "What are profiles for?",
              text: "Each profile has its own key and its own contacts. You can create several. For example, you can create one profile for work and another for personal communication."),
    HowToStep(title: "How strong is the encryption?",
              text: "Chats use Signal's own libsignal library — the same protocol as Signal itself, with post-quantum protection on every message, not just the handshake. Password mode and photos use Argon2id and AES-256-GCM. Kryptos contains no home-made cryptography."),
]

struct FAQView: View {
    var body: some View {
        List {
            ForEach(Array(faqItems.enumerated()), id: \.offset) { _, item in
                DisclosureGroup {
                    Text(item.text)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .padding(.vertical, 4)
                } label: {
                    Text(item.title)
                        .font(.callout.weight(.medium))
                        .foregroundStyle(.primary)
                }
            }
        }
        .navigationTitle("Questions and answers")
        .navigationBarTitleDisplayMode(.inline)
    }
}
