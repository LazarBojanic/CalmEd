import Foundation
import Combine
import StoreKit

@MainActor
final class StoreKitManager: ObservableObject {

    static let shared = StoreKitManager()

    @Published var purchasedProductIDs: Set<String> = []

    private let appAccessProductID = "app_access"

    private var operationInProgress = false

    private var transactionListener: Task<Void, Never>?

    private nonisolated(unsafe) var restoreObserver: NSObjectProtocol?

    private nonisolated(unsafe) var finishObserver: NSObjectProtocol?

    init() {

        transactionListener = listenForTransactions()

        restoreObserver = NotificationCenter.default.addObserver(
            forName: NSNotification.Name("TriggerAppleRestore"),
            object: nil,
            queue: .main
        ) { [weak self] note in

            guard let requestID =
                note.userInfo?["requestId"] as? String
            else {
                return
            }

            let manual =
                note.userInfo?["manual"] as? String == "true"

            Task { @MainActor in
                await self?.restorePurchases(
                    requestID: requestID,
                    manual: manual
                )
            }
        }

        finishObserver = NotificationCenter.default.addObserver(
            forName: NSNotification.Name("TriggerAppleFinish"),
            object: nil,
            queue: .main
        ) { [weak self] note in

            guard let requestID =
                note.userInfo?["requestId"] as? String,
                  let transactionID =
                note.userInfo?["transactionId"] as? String
            else {
                return
            }

            Task { @MainActor in
                await self?.finishTransaction(
                    requestID: requestID,
                    transactionID: transactionID
                )
            }
        }
    }

    deinit {

        transactionListener?.cancel()

        if let restoreObserver {
            NotificationCenter.default.removeObserver(
                restoreObserver
            )
        }

        if let finishObserver {
            NotificationCenter.default.removeObserver(
                finishObserver
            )
        }
    }

    private func transactionInfo(
        _ transaction: Transaction
    ) -> [String: Any] {

        var info: [String: Any] = [
            "transactionId": transaction.id.description,
            "productId": transaction.productID
        ]

        if let accountToken = transaction.appAccountToken {
            info["appAccountId"] =
                accountToken.uuidString.lowercased()
        }

        return info
    }

    private func postPurchaseResult(
        requestID: String,
        status: String,
        transaction: Transaction? = nil
    ) {

        var info: [String: Any] = [
            "requestId": requestID,
            "status": status
        ]

        if let transaction {
            info.merge(transactionInfo(transaction)) {
                _, new in new
            }
        }

        NotificationCenter.default.post(
            name: NSNotification.Name("OnApplePurchaseResult"),
            object: nil,
            userInfo: info
        )
    }

    private func postRestoreComplete(
        requestID: String,
        status: String
    ) {

        NotificationCenter.default.post(
            name: NSNotification.Name("OnAppleRestoreComplete"),
            object: nil,
            userInfo: [
                "requestId": requestID,
                "status": status
            ]
        )
    }

    private func postFinishResult(
        requestID: String,
        success: Bool
    ) {

        NotificationCenter.default.post(
            name: NSNotification.Name("OnAppleFinishResult"),
            object: nil,
            userInfo: [
                "requestId": requestID,
                "status": success ? "success" : "failed"
            ]
        )
    }

    private func updatePurchasedProducts(
        _ transaction: Transaction
    ) {

        if transaction.revocationDate == nil {
            purchasedProductIDs.insert(
                transaction.productID
            )
        } else {
            purchasedProductIDs.remove(
                transaction.productID
            )
        }
    }

    private func listenForTransactions() -> Task<Void, Never> {

        Task { [weak self] in

            for await result in Transaction.updates {

                guard let self else {
                    return
                }

                guard case .verified(let transaction) = result,
                      transaction.productID == self.appAccessProductID
                else {
                    continue
                }

                self.updatePurchasedProducts(transaction)

                guard transaction.revocationDate == nil else {
                    continue
                }

                NotificationCenter.default.post(
                    name: NSNotification.Name(
                        "OnApplePurchaseSuccess"
                    ),
                    object: nil,
                    userInfo: self.transactionInfo(transaction)
                )
            }
        }
    }

    func purchase(
        productID: String,
        requestID: String,
        appAccountID: String
    ) async {

        guard !operationInProgress else {

            postPurchaseResult(
                requestID: requestID,
                status: "busy"
            )

            return
        }

        operationInProgress = true

        defer {
            operationInProgress = false
        }

        do {

            guard productID == appAccessProductID,
                  let accountToken = UUID(
                    uuidString: appAccountID
                  )
            else {
                throw StoreError.invalidAccount
            }

            let products = try await Product.products(
                for: [productID]
            )

            guard let product = products.first else {
                throw StoreError.productNotFound
            }

            let result = try await product.purchase(
                options: [
                    .appAccountToken(accountToken)
                ]
            )

            switch result {

            case .success(let verification):

                guard case .verified(let transaction) = verification,
                      transaction.revocationDate == nil
                else {
                    throw StoreError.failedVerification
                }

                updatePurchasedProducts(transaction)

                postPurchaseResult(
                    requestID: requestID,
                    status: "success",
                    transaction: transaction
                )

            case .userCancelled:

                postPurchaseResult(
                    requestID: requestID,
                    status: "cancelled"
                )

            case .pending:

                postPurchaseResult(
                    requestID: requestID,
                    status: "pending"
                )

            @unknown default:

                postPurchaseResult(
                    requestID: requestID,
                    status: "uncertain"
                )
            }

        } catch StoreKitError.userCancelled {

            postPurchaseResult(
                requestID: requestID,
                status: "cancelled"
            )

        } catch {

            postPurchaseResult(
                requestID: requestID,
                status: "failed"
            )
        }
    }

    func restorePurchases(
        requestID: String,
        manual: Bool
    ) async {

        guard !operationInProgress else {

            postRestoreComplete(
                requestID: requestID,
                status: "busy"
            )

            return
        }

        operationInProgress = true

        defer {
            operationInProgress = false
        }

        do {

            if manual {
                try await AppStore.sync()
            }

            var seen = Set<UInt64>()
            var verificationFailed = false

            func process(
                _ result: VerificationResult<Transaction>
            ) {

                switch result {

                case .verified(let transaction):

                    guard transaction.productID == appAccessProductID,
                          transaction.revocationDate == nil
                    else {
                        return
                    }

                    guard seen.insert(transaction.id).inserted else {
                        return
                    }

                    updatePurchasedProducts(transaction)

                    var info = transactionInfo(transaction)

                    info["requestId"] = requestID

                    NotificationCenter.default.post(
                        name: NSNotification.Name(
                            "OnAppleRestorePurchase"
                        ),
                        object: nil,
                        userInfo: info
                    )

                case .unverified(let transaction, _):

                    if transaction.productID == appAccessProductID {
                        verificationFailed = true
                    }
                }
            }

            for await result in Transaction.unfinished {
                process(result)
            }

            for await result in Transaction.currentEntitlements {
                process(result)
            }

            postRestoreComplete(
                requestID: requestID,
                status: verificationFailed
                    ? "failed"
                    : "success"
            )

        } catch StoreKitError.userCancelled {

            postRestoreComplete(
                requestID: requestID,
                status: "cancelled"
            )

        } catch {

            postRestoreComplete(
                requestID: requestID,
                status: "failed"
            )
        }
    }

    func finishTransaction(
        requestID: String,
        transactionID: String
    ) async {

        guard !operationInProgress else {

            postFinishResult(
                requestID: requestID,
                success: false
            )

            return
        }

        operationInProgress = true

        defer {
            operationInProgress = false
        }

        for await result in Transaction.unfinished {

            guard case .verified(let transaction) = result,
                  transaction.id.description == transactionID,
                  transaction.productID == appAccessProductID,
                  transaction.revocationDate == nil
            else {
                continue
            }

            await transaction.finish()

            postFinishResult(
                requestID: requestID,
                success: true
            )

            return
        }

        for await result in Transaction.currentEntitlements {

            guard case .verified(let transaction) = result,
                  transaction.id.description == transactionID,
                  transaction.productID == appAccessProductID,
                  transaction.revocationDate == nil
            else {
                continue
            }

            // The transaction has already been finished.

            postFinishResult(
                requestID: requestID,
                success: true
            )

            return
        }

        postFinishResult(
            requestID: requestID,
            success: false
        )
    }
}

enum StoreError: Error {
    case failedVerification
    case productNotFound
    case invalidAccount
}