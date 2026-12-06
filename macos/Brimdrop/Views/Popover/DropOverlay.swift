import SwiftUI

struct DropOverlay: View {
    let deviceName: String

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(Color.primary.opacity(0.05))
                .overlay {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.32), lineWidth: 1.5)
                }
                .padding(8)

            VStack(spacing: 8) {
                BrimIconWell(systemName: "arrow.down.doc", size: 38, iconSize: 17, emphasized: true)

                VStack(spacing: 2) {
                    Text("Drop to send to \(deviceName)")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.primary)
                    Text("Files and folders keep their structure")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 14)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(Brim.borderSubtle, lineWidth: 0.75)
            }
            .shadow(color: Color.black.opacity(0.16), radius: 10, y: 4)
        }
        .allowsHitTesting(false)
    }
}
