package br.com.wdc.store.presentation.presenter.restricted.receipt;

import java.util.Objects;

import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.ScopeSlot;
import br.com.wdc.store.presentation.StoreApplication;
import br.com.wdc.store.presentation.exception.PurchaseNotFoundException;
import br.com.wdc.store.presentation.presenter.restricted.home.HomeKeys;
import br.com.wdc.store.presentation.presenter.restricted.receipt.calls.ReceiptQuery;
import br.com.wdc.store.presentation.presenter.restricted.receipt.structs.ReceiptForm;

public class ReceiptPresenter extends AbstractCubePresenter<StoreApplication> {

    // :: Private Class Fields

    // :: Public Instance Fields

    public final ReceiptScope scope = bind(new ReceiptScope());

    // :: Internal Instance Fields

    private ScopeSlot ownerSlot;

    // :: Constructor

    public ReceiptPresenter(StoreApplication app) {
        super(app);
        this.scope.onOpenProducts = action(1, () -> new HomeKeys(this.app).flip());
    }

    // :: Cube API

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        var keys = new ReceiptKeys(this.app, intent);
        var shownId = this.shownPurchaseId();
        var pPurchaseId = keys.purchaseId() != null ? keys.purchaseId() : shownId;
        if (pPurchaseId == null) {
            // No usable id in the address: nothing to show; go to the home, with the intent in transit
            new HomeKeys(this.app, intent).flip();
            return false;
        }
        this.scope.notifySuccess.set(keys.purchaseMade());

        if (!Objects.equals(pPurchaseId, shownId)) {
            this.scope.receipt.set(this.loadReceipt(pPurchaseId));
        }

        // Read on every call: a reused presenter goes where its parent puts it now, not where it was first put
        this.ownerSlot = keys.parentSlot();
        if (initialization) {

            if (this.scope.receipt.get() == null) {
                throw new AssertionError("Missing receipt");
            }
            update();
        }

        this.ownerSlot.setScope(this.scope);

        return true;
    }

    @Override
    public void publishParameters(CubeIntent intent) {
        new ReceiptKeys(this.app, intent)
                .withPurchaseId(this.shownPurchaseId());
    }

    /** The purchase whose receipt is shown: kept in the scope, so a failed navigation gives it back with the receipt. */
    private Long shownPurchaseId() {
        var receipt = this.scope.receipt.get();
        return receipt != null ? receipt.purchaseId : null;
    }

    // :: Data Loaders

    private ReceiptForm loadReceipt(Long purchaseId) {
        var receipt = new ReceiptQuery()
                .withPurchaseId(purchaseId)
                .withUserId(this.app.getSubject().getId())
                .run();
        if (receipt == null) {
            throw new PurchaseNotFoundException();
        }
        return receipt;
    }

}
