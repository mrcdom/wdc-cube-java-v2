# 0038. The cart buys at the total it shows

- **Date:** 2026-12-03
- **Status:** Accepted

## Context

A cart keeps, for each product, the price the product had when it went in. A cart restored from the session reads the prices again. The purchase is priced by the server: the item repository takes each product's current price as it inserts the item. If a price changed between "add to cart" and "buy", the purchase was charged at the new price. The user had confirmed the total on the screen and found another total on the receipt, with nothing said about it.

The quantities had no bound either. Adding the same product again summed in an `int` with no ceiling, and the cart kept in the session took whatever number it carried.

## Decision

**When the user asks to buy, the cart reads the current prices again and buys only if the total they give is the one on the screen.**

- `CartPresenter.buy` runs `ProductPricesQuery`, one query for the cart's products, then `CartManager.reprice`, and compares the totals before and after, in cents.
- **Another total: nothing is bought.** The rows and the total take the current prices, and the cart shows a notice (`error.cart.pricesChanged`) asking the user to check the new total and buy again. The next "buy" goes through if nothing changed again.
- **A product that no longer exists** leaves the cart, and the cart says so (`error.cart.productNotFound`). Nothing is bought.
- **A cart holds at most `CartManager.MAX_QUANTITY` (9,999) of each product.** A quantity asked beyond that is kept at the maximum, and the cart tells the user (`error.cart.quantityAboveMaximum`), including when the excess came from the product screen.
- **Once the purchase is recorded, nothing tells the user to try again.** A failure while opening the receipt is the application's unexpected-error alert, and the cart's rows still follow the cart, which is now empty.

## Consequences

- The total the user confirms is the total charged, except in one window: the price read and the purchase are two steps, and a price changed between them is charged as the server has it. Closing that window would mean sending the expected prices with the purchase, for the server to refuse on a mismatch. That changes the API and its data policy, and was not done.
- Prices that changed but still add up to the total shown are bought without a notice: the rule is about the value shown.
- The cart saved in the session holds products and quantities, not prices, so it does not change.
