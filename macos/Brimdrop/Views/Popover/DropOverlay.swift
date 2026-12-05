import SwiftUI

struct DropOverlay: View {
    let deviceName: String

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(Brim.accent.opacity(0.08))
                .overlay {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .strokeBorder(Brim.accent, lineWidth: 1.5)
                }
                .padding(6)

            VStack(spacing: Brim.sp8) {
                Image(systemName: "arrow.down.doc.fill")
                    .font(.system(size: 24, weight: .medium))
                    .foregroundStyle(Brim.accent)

                Text("Drop to send to \(deviceName)")
                    .font(.headline)
                    .foregroundStyle(.primary)
            }
            .padding(.horizontal, Brim.sp16)
            .padding(.vertical, Brim.sp12)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .allowsHitTesting(false)
    }
}
