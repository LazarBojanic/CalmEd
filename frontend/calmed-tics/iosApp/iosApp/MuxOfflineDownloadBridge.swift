import Foundation
import AVFoundation

@preconcurrency import MuxPlayerSwift
@preconcurrency import Shared

@MainActor
final class MuxOfflineDownloadBridge: NSObject, @preconcurrency IosOfflineDownloadBridge {

    private weak var listener: IosOfflineDownloadListener?
    private var tasks: [String: Task<Void, Never>] = [:]

    func startObserving(listener: IosOfflineDownloadListener) {
        self.listener = listener
    }

    func resumePendingDownloads() {
        MuxOfflineAccessManager.shared.resumePendingDownloadTasks()
        refresh()
    }

    func refresh() {
        Task { @MainActor in
            await publishDownloadedAssets()

            let inProgress = await MuxOfflineAccessManager.shared.allInProcessTasks()
            for (playbackID, stream) in inProgress {
                observeDownload(playbackId: playbackID, stream: stream)
            }
        }
    }

    func startDownload(
        playbackId: String,
        token: String?,
        title: String?,
        maxResolution: String
    ) {
        let playbackOptions: PlaybackOptions
        if let token, !token.isEmpty {
            playbackOptions = PlaybackOptions(playbackToken: token)
        } else {
            playbackOptions = makePlaybackOptions(for: maxResolution)
        }

        let downloadOptions = DownloadOptions(readableTitle: title ?? playbackId)

        listener?.onDownloadState(
            playbackId: playbackId,
            status: "Starting",
            progress: 0,
            title: title
        )

        Task { @MainActor in
            let stream = await MuxOfflineAccessManager.shared.startDownload(
                playbackID: playbackId,
                playbackOptions: playbackOptions,
                downloadOptions: downloadOptions
            )
            observeDownload(playbackId: playbackId, stream: stream)
        }
    }

    func removeDownload(playbackId: String) {
        tasks[playbackId]?.cancel()
        tasks[playbackId] = nil

        Task { @MainActor in
            await MuxOfflineAccessManager.shared.removeDownload(playbackID: playbackId)
            listener?.onDownloadRemoved(playbackId: playbackId)
        }
    }

    private func publishDownloadedAssets() async {
        let assets = await MuxOfflineAccessManager.shared.allDownloadedAssets()
        for asset in assets {
            let title = asset.downloadOptions.readableTitle
            switch asset.assetStatus {
            case .playable:
            excludeDownloadedAssetFromBackup(asset)
                listener?.onDownloadState(
                    playbackId: asset.playbackID,
                    status: "Downloaded",
                    progress: 100,
                    title: title
                )
            case .expired:
                listener?.onDownloadState(
                    playbackId: asset.playbackID,
                    status: "Expired",
                    progress: -1,
                    title: title
                )
            case .redownloadWhenOnline:
                listener?.onDownloadState(
                    playbackId: asset.playbackID,
                    status: "Failed",
                    progress: -1,
                    title: title
                )
            }
        }
    }

    private func observeDownload(
        playbackId: String,
        stream: AsyncThrowingStream<MuxPlayerSwift.DownloadEvent, Error>
    ) {
        tasks[playbackId]?.cancel()
        tasks[playbackId] = Task { @MainActor in
            do {
                for try await event in stream {
                    if Task.isCancelled { return }
                    switch event {
                    case .started:
                        listener?.onDownloadState(
                            playbackId: playbackId,
                            status: "Downloading",
                            progress: 0,
                            title: nil
                        )
                    case .waitingForConnectivity:
                        listener?.onDownloadState(
                            playbackId: playbackId,
                            status: "Queued",
                            progress: -1,
                            title: nil
                        )
                    case .progress(let percent):
                        listener?.onDownloadState(
                            playbackId: playbackId,
                            status: "Downloading",
                            progress: percent,
                            title: nil
                        )
                    case .completed(let asset):
                        let title = asset.downloadOptions.readableTitle
                        if asset.avAssetIfPlayable() != nil {

                            excludeDownloadedAssetFromBackup(asset)
                            listener?.onDownloadState(
                                playbackId: playbackId,
                                status: "Downloaded",
                                progress: 100,
                                title: title
                            )
                        } else {
                            listener?.onDownloadState(
                                playbackId: playbackId,
                                status: "Failed",
                                progress: -1,
                                title: title
                            )
                        }
                    }
                }
            } catch {
                if !Task.isCancelled {
                    listener?.onDownloadState(
                        playbackId: playbackId,
                        status: "Failed",
                        progress: -1,
                        title: nil
                    )
                }
            }
            tasks[playbackId] = nil
        }
    }
private func excludeDownloadedAssetFromBackup(
    _ asset: DownloadedAsset
) {
    guard let localURL = asset.avAssetIfPlayable()?.url,
          localURL.isFileURL else {
        NSLog("CalmEd: Offline asset location unavailable.")
        return
    }

    var protectedURL = localURL
        .resolvingSymlinksInPath()
        .standardizedFileURL

    let appDirectory = URL(
        fileURLWithPath: NSHomeDirectory(),
        isDirectory: true
    )
    .resolvingSymlinksInPath()
    .standardizedFileURL

    guard protectedURL.path.hasPrefix(
        appDirectory.path + "/"
    ) else {
        NSLog("CalmEd: Offline asset is outside the application container.")
        return
    }

    do {
        var values = URLResourceValues()

        values.isExcludedFromBackup = true

        try protectedURL.setResourceValues(values)

        let verifiedValues = try URL(
            fileURLWithPath: protectedURL.path
        ).resourceValues(
            forKeys: [.isExcludedFromBackupKey]
        )

        if verifiedValues.isExcludedFromBackup == true {
            #if DEBUG
            NSLog("CalmEd: Offline asset backup exclusion verified.")
            #endif
        } else {
            NSLog("CalmEd: Offline asset backup exclusion not verified.")
        }

    } catch {
        NSLog("CalmEd: Unable to exclude offline asset from backup.")
    }
}
    private func makePlaybackOptions(for maxResolution: String) -> PlaybackOptions {
        switch maxResolution {
        case "480p":
            return PlaybackOptions(
                maximumResolutionTier: .upTo720p,
                minimumResolutionTier: .atLeast480p
            )
        case "720p":
            return PlaybackOptions(maximumResolutionTier: .upTo720p)
        case "1080p":
            return PlaybackOptions(maximumResolutionTier: .upTo1080p)
        default:
            return PlaybackOptions()
        }
    }
}
