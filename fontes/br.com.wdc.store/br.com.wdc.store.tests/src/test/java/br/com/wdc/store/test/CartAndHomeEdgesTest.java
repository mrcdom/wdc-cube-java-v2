package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;

import org.junit.Test;

import br.com.wdc.framework.cube.CubeNavigation;
import br.com.wdc.framework.domain.exception.OfflineException;
import br.com.wdc.store.domain.StoreTransactions;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductRepository;
import br.com.wdc.store.domain.purchase.PurchaseCriteria;
import br.com.wdc.store.domain.purchase.PurchaseRepository;
import br.com.wdc.store.presentation.StorageKeys;
import br.com.wdc.store.presentation.presenter.open.login.structs.Subject;
import br.com.wdc.store.presentation.presenter.open.login.LoginKeys;
import br.com.wdc.store.presentation.presenter.restricted.cart.CartManager;
import br.com.wdc.store.scripts.sgbd.DBReset;
import br.com.wdc.store.test.mock.StoreApplicationMock;
import br.com.wdc.store.test.mock.viewimpl.CartViewMock;
import br.com.wdc.store.test.mock.viewimpl.HomeViewMock;
import br.com.wdc.store.test.mock.viewimpl.LoginViewMock;
import br.com.wdc.store.test.mock.viewimpl.ProductViewMock;
import br.com.wdc.store.test.mock.viewimpl.ReceiptViewMock;
import br.com.wdc.store.test.util.BasePresentationTest;

/**
 * The cart buys at the total it shows and keeps each quantity within its bound; the Home opens even when a product of
 * the kept cart cannot be read, forgets a complaint once the user does something else, and takes any page number.
 */
public class CartAndHomeEdgesTest extends BasePresentationTest {

    private static HomeViewMock signIn(StoreApplicationMock app) {
        new LoginKeys(app).flip();
        var rootView = app.getRootView();
        var loginView = LoginViewMock.cast(app.viewOf(rootView.scope.content.get()));
        loginView.scope.userName.set("jdoe");
        loginView.scope.onEnter.run("jdoe", "jdoe");
        return HomeViewMock.cast(app.viewOf(rootView.scope.content.get()));
    }

    private CartViewMock addToCart(HomeViewMock homeView, long productId, int quantity) {
        return addToCart(this.app, homeView, productId, quantity);
    }

    private static CartViewMock addToCart(StoreApplicationMock app, HomeViewMock homeView, long productId,
            int quantity) {
        homeView.getProductsPanelScope().onOpenProduct.run(productId);
        var productView = ProductViewMock.cast(app.viewOf(homeView.scope.content.get()));
        productView.scope.onAddToCart.run(quantity);
        return CartViewMock.cast(app.viewOf(homeView.scope.content.get()));
    }

    /** An application that, while {@code failing}, cannot tell its user to a navigation: the Home cannot open. */
    static final class HomeFailsApp extends StoreApplicationMock {

        boolean failing;

        @Override
        public Subject getSubject() {
            if (this.failing && StackWalker.getInstance()
                    .walk(frames -> frames.anyMatch(f -> f.getClassName()
                            .equals(CubeNavigation.class.getName())))) {
                throw new IllegalStateException("the home failed");
            }
            return super.getSubject();
        }
    }

    private static void setPrice(long productId, double price) {
        StoreTransactions.BEAN.get()
                .requiredCall(tx -> ProductRepository.BEAN.get()
                        .update(new Product()
                                .withId(productId)
                                .withPrice(price)));
    }

    private static long purchasesOfJdoe() {
        return PurchaseRepository.BEAN.get()
                .count(new PurchaseCriteria()
                        .withUserId(DBReset.JOHN_DOE_ID));
    }

    // :: The cart

    @Test
    public void removingTheLastItem_whenTheHomeFailsToOpen_leavesTheCartShowingWhatItHolds() {
        var failing = new HomeFailsApp();
        try {
            var homeView = signIn(failing);
            var cartView = addToCart(failing, homeView, DBReset.WILSON_BALL_ID, 1);
            var row = cartView.scope.rows.get()
                    .get(0);

            failing.failing = true;
            row.onRemove.run();
            failing.failing = false;

            assertSame("the cart stays", cartView.scope, homeView.scope.content.get());
            assertEquals("no row of the item that left", List.of(), cartView.scope.rows.get());
            assertEquals(0, failing.getCart()
                    .getSize());
            assertEquals(Integer.valueOf(1), failing.getRootView().scope.errorSeq.get());
        } finally {
            failing.release();
        }
    }

    @Test
    public void addingPastTheMost_keepsTheMost_andTheCartSaysSo() {
        var homeView = signIn(this.app);
        var cartView = addToCart(homeView, DBReset.WILSON_BALL_ID, CartManager.MAX_QUANTITY);
        assertEquals(Integer.valueOf(0), cartView.scope.errorCode.get());

        cartView = addToCart(homeView, DBReset.WILSON_BALL_ID, Integer.MAX_VALUE);

        assertEquals(CartManager.MAX_QUANTITY, this.app.getCart()
                .getCartItems()
                .get(0).quantity);
        assertEquals(Integer.valueOf(8), cartView.scope.errorCode.get());
    }

    @Test
    public void aQuantitySetPastTheMost_isKeptAtIt() {
        var homeView = signIn(this.app);
        var cartView = addToCart(homeView, DBReset.WILSON_BALL_ID, 1);

        cartView.scope.rows.get()
                .get(0).onModifyQuantity.run(CartManager.MAX_QUANTITY + 1);

        assertEquals(Integer.valueOf(CartManager.MAX_QUANTITY), cartView.scope.rows.get()
                .get(0).quantity.get());
        assertEquals(Integer.valueOf(8), cartView.scope.errorCode.get());
    }

    @Test
    public void aPriceChangedBeforeBuying_isShown_notBought_andTheNextBuyGoesThrough() {
        var homeView = signIn(this.app);
        var cartView = addToCart(homeView, DBReset.FLASH_DRIVE_2GB_ID, 2);
        assertEquals(32.0, cartView.scope.total.get(), 0.001);
        var before = purchasesOfJdoe();

        setPrice(DBReset.FLASH_DRIVE_2GB_ID, 20.0);
        cartView.scope.onBuy.run();

        assertEquals(Integer.valueOf(7), cartView.scope.errorCode.get());
        assertEquals(40.0, cartView.scope.total.get(), 0.001);
        assertEquals(before, purchasesOfJdoe());

        cartView.scope.onBuy.run();

        assertEquals(before + 1, purchasesOfJdoe());
        ReceiptViewMock.cast(this.app.viewOf(homeView.scope.content.get()));
    }

    @Test
    public void pricesUnchanged_buyAtOnce() {
        var homeView = signIn(this.app);
        var cartView = addToCart(homeView, DBReset.FLASH_DRIVE_2GB_ID, 1);
        var before = purchasesOfJdoe();

        cartView.scope.onBuy.run();

        assertEquals(before + 1, purchasesOfJdoe());
        ReceiptViewMock.cast(this.app.viewOf(homeView.scope.content.get()));
    }

    // :: The Home

    @Test
    public void aKeptProductThatCannotBeRead_doesNotKeepTheUserOutOfTheHome() {
        var repo = ProductRepository.BEAN.get();
        InvocationHandler failing = (proxy, method, args) -> {
            if (method.getName().equals("fetchById")) {
                throw new OfflineException(new java.io.IOException("the database went away"));
            }
            try {
                return method.invoke(repo, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        var reloaded = new StoreApplicationMock();
        reloaded.clientSessionStore()
                .set(StorageKeys.CART, DBReset.JOHN_DOE_ID + "|" + DBReset.WILSON_BALL_ID + ":1");
        ProductRepository.BEAN.set((ProductRepository) Proxy.newProxyInstance(ProductRepository.class.getClassLoader(),
                new Class<?>[] { ProductRepository.class }, failing));
        try {
            var home = signIn(reloaded);

            assertEquals(Integer.valueOf(0), home.scope.cartItemCount.get());
            assertTrue(reloaded.getCart()
                    .getCartItems()
                    .isEmpty());
        } finally {
            ProductRepository.BEAN.set(repo);
            reloaded.release();
        }
    }

    @Test
    public void aComplaintOfTheHome_isForgottenOnTheNextAction() {
        var homeView = signIn(this.app);
        homeView.getProductsPanelScope().onOpenProduct.run(-1L);
        assertEquals(Integer.valueOf(6), homeView.scope.errorCode.get());

        homeView.getPurchasesPanelScope().onItemSizeCapacityChanged.run(5);
        homeView.getPurchasesPanelScope().onPageChange.run(1);

        assertEquals(Integer.valueOf(0), homeView.scope.errorCode.get());
    }

    @Test
    public void anyPageNumberAndCapacity_areTakenWithinBounds() {
        var homeView = signIn(this.app);
        var panel = homeView.getPurchasesPanelScope();

        panel.onItemSizeCapacityChanged.run(Integer.MAX_VALUE);
        panel.onPageChange.run(Integer.MAX_VALUE);

        assertTrue(panel.pageSize.get() <= 1_000);
        assertTrue(panel.page.get() >= 0);
        assertEquals(0, homeView.scope.errorCode.get()
                .intValue());
    }
}
