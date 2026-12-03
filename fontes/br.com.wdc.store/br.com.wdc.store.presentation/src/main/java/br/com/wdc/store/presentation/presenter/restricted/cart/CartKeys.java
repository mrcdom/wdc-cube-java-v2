package br.com.wdc.store.presentation.presenter.restricted.cart;

import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePlace;
import br.com.wdc.store.presentation.StoreApplication;
import br.com.wdc.store.presentation.presenter.restricted.home.HomeKeys;

/**
 * The keys of the cart place: where navigating to it starts, and what it is told on the way. See {@link RootKeys}.
 */
public final class CartKeys extends HomeKeys {

    public static final String PREFIX = "ct";

    public static final CubePlace PLACE = HomeKeys.PLACE.child("cart", CartPresenter::new);

    private static final class A {
        /** Set by the product screen when what it added passed the most a cart takes: the cart tells the user. */
        static final String QUANTITY_LIMITED = PREFIX + "-quantity-limited";
    }

    public CartKeys(StoreApplication app) {
        this(app, null);
    }

    public CartKeys(StoreApplication app, CubeIntent intent) {
        super(app, intent, PLACE);
    }

    /**
     * Whether the cart is opened right after an addition that was kept at the most a cart takes (not from the address).
     * The product screen leaves for the cart when it adds, so a notice on it would never be seen: it comes here, next
     * to the row that shows the quantity kept.
     */
    public boolean quantityLimited() {
        return Boolean.TRUE.equals(intent().getAttribute(A.QUANTITY_LIMITED));
    }

    public CartKeys withQuantityLimited(boolean limited) {
        intent().setAttribute(A.QUANTITY_LIMITED, limited ? Boolean.TRUE : null);
        return this;
    }
}
