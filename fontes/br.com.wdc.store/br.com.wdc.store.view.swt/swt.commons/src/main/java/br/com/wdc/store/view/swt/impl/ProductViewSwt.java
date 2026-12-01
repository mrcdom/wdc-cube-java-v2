package br.com.wdc.store.view.swt.impl;

import static br.com.wdc.store.view.swt.util.GridDataUtils.*;

import java.util.Arrays;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Label;

import br.com.wdc.store.i18n.StoreMessages;
import br.com.wdc.store.presentation.presenter.restricted.products.ProductScope;
import br.com.wdc.store.view.swt.AbstractViewSwt;
import br.com.wdc.store.view.swt.SwtApp;
import br.com.wdc.store.view.swt.components.ErrorBanner;
import br.com.wdc.store.view.swt.theme.Surface;
import br.com.wdc.store.view.swt.theme.Theme;
import br.com.wdc.store.view.swt.util.I18n;
import br.com.wdc.store.view.swt.util.ProductImageCache;
import br.com.wdc.store.view.swt.util.SwtDom;

public class ProductViewSwt extends AbstractViewSwt {

    public Supplier<ProductScope> scopeSupplier;
    public Runnable onOpenProducts;
    public IntConsumer onAddToCart;

    /** What the page was drawn from (the product's fields); {@code null} before the first drawing. */
    private List<Object> drawnProduct;
    private int quantity = 1;
    private Label qtyLabel;
    private ErrorBanner errorBanner;

    public ProductViewSwt(SwtApp app) {
        super("product", app);
    }

    @Override
    public void doUpdate() {
        var current = this.scopeSupplier != null ? this.scopeSupplier.get() : null;
        var product = current != null ? current.product.get() : null;
        var shown = product != null
                ? Arrays.<Object>asList(product.id, product.name, product.description, product.price)
                : List.<Object>of();
        if (!shown.equals(this.drawnProduct)) {
            // Another product (or the same one changed): the page is drawn again, from a quantity of one
            var redraw = this.drawnProduct != null;
            this.drawnProduct = shown;
            for (var child : this.element.getChildren()) {
                child.dispose();
            }
            this.quantity = 1;
            this.errorBanner = null;
            render();
            if (redraw) {
                this.element.layout(true, true);
            }
        }
        // Update error visibility
        if (errorBanner != null && !errorBanner.isDisposed()) {
            var scope = this.scopeSupplier != null ? this.scopeSupplier.get() : null;
            var message = scope != null ? scope.errorMessage.get() : null;
            boolean showError = message != null;
            if (showError) {
                errorBanner.setMessage(I18n.text(message));
            }
            if (showError != errorBanner.isShown()) {
                errorBanner.setShown(showError);
                // Recompute scroll size passing the actual viewport width so
                // Label(SWT.WRAP) children recalculate their wrapped height.
                var content = errorBanner.getParent();
                var scrolled = (org.eclipse.swt.custom.ScrolledComposite) content.getParent();
                int vw = scrolled.getClientArea().width;
                content.setSize(content.computeSize(vw > 0 ? vw : SWT.DEFAULT, SWT.DEFAULT));
            }
        }
    }

    private void render() {
        var scope = this.scopeSupplier != null ? this.scopeSupplier.get() : null;
        var product = scope != null ? scope.product.get() : null;
        String name = product != null ? product.name : "";
        String description = product != null ? product.description : "";
        double price = product != null ? product.price : 0;
        long productId = product != null ? product.id : -1;

        SwtDom.render(this.element, (dom, _root) -> {
            dom.scrolledPage(page -> {
                // Title
                page.label(lbl -> {
                    lbl.setText(name);
                    lbl.setFont(Theme.FONT_TITLE);
                    lbl.setForeground(Theme.FG_TEXT_DARK);
                    lbl.setBackground(Theme.BG_PAGE);
                    lbl.setLayoutData(gdFillH(new GridData()));
                });

                // Blue divider
                page.accentLine(3, 8);

                // Description card — composite with Label(SWT.WRAP) per bullet;
                // SWT computes height naturally without any paint-time layout calls.
                var lines = parseDescription(description);
                page.col(descCard -> {
                    var cardGd = new GridData();
                    gdFillH(cardGd);
                    gdIndent(cardGd, 0, 16);
                    descCard.setLayoutData(cardGd);
                    // BG_PAGE so that the corners outside the rounded card rect blend
                    // with the page background instead of showing a white square (GTK).
                    descCard.setBackground(Theme.BG_PAGE);
                    var cardLayout = (GridLayout) descCard.getLayout();
                    cardLayout.marginLeft = 28;
                    cardLayout.marginRight = 16;
                    cardLayout.marginTop = 20;
                    cardLayout.marginBottom = 16;
                    cardLayout.verticalSpacing = 4;
                    descCard.addPaintListener(e -> Surface.drawCard(e.gc, descCard.getClientArea(), 16));
                    for (var line : lines) {
                        if (!line.isBlank()) {
                            page.label(SWT.WRAP, lbl -> {
                                lbl.setText("\u2022  " + line.trim());
                                lbl.setFont(Theme.FONT_SUBTITLE);
                                lbl.setForeground(Theme.FG_TEXT_DARK);
                                lbl.setBackground(Theme.BG_WHITE);
                                lbl.setLayoutData(gdFillH(new GridData()));
                            });
                        }
                    }
                });

                // Price + Image row
                page.row(2, row -> {
                    var rowGd = new GridData();
                    gdCenter(rowGd);
                    gdGrabH(rowGd);
                    gdIndent(rowGd, 0, 20);
                    row.setLayoutData(rowGd);
                    row.setBackground(Theme.BG_PAGE);
                    var rowLayout = (GridLayout) row.getLayout();
                    rowLayout.horizontalSpacing = 32;

                    // Left column: price + qty
                    page.col(leftCol -> {
                        leftCol.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
                        leftCol.setBackground(Theme.BG_PAGE);
                        var leftLayout = (GridLayout) leftCol.getLayout();
                        leftLayout.verticalSpacing = 12;

                        // Price badge
                        String priceText = price > 0 ? Theme.formatPrice(price) : "";
                        page.canvas(SWT.DOUBLE_BUFFERED, priceBadge -> {
                            var badgeGd = gdCenter(new GridData());
                            badgeGd.widthHint = 160;
                            badgeGd.heightHint = 48;
                            priceBadge.setLayoutData(badgeGd);
                            priceBadge.setBackground(Theme.BG_PAGE);
                            priceBadge.addPaintListener(e -> paintPriceBadge(e.gc, priceBadge.getBounds(), priceText));
                        });

                        // Quantity row
                        page.row(4, qtyRow -> {
                            qtyRow.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
                            qtyRow.setBackground(Theme.BG_PAGE);
                            var qtyLayout = (GridLayout) qtyRow.getLayout();
                            qtyLayout.horizontalSpacing = 10;

                            page.label(lbl -> {
                                lbl.setText(I18n.text(StoreMessages.CART_QUANTITY));
                                lbl.setFont(Theme.FONT_QTY);
                                lbl.setForeground(Theme.FG_TEXT_SUBTLE);
                                lbl.setBackground(Theme.BG_PAGE);
                            });

                            page.iconButton(Theme.ICON_DASH, Theme.BG_PAGE, btn -> {
                                btn.addListener(SWT.MouseUp, evt -> {
                                    if (this.quantity > 1) {
                                        this.quantity--;
                                        qtyLabel.setText(String.valueOf(this.quantity));
                                        qtyLabel.getParent().layout(true);
                                    }
                                });
                            });

                            this.qtyLabel = page.label(SWT.CENTER, lbl -> {
                                lbl.setText("1");
                                lbl.setFont(Theme.FONT_QTY_VALUE);
                                lbl.setForeground(Theme.FG_TEXT_DARK);
                                lbl.setBackground(Theme.BG_PAGE);
                                var qtyGd = new GridData();
                                gdCenter(qtyGd);
                                gdWidth(qtyGd, 28);
                                lbl.setLayoutData(qtyGd);
                            });

                            page.iconButton(Theme.ICON_PLUS, Theme.BG_PAGE, btn -> {
                                btn.addListener(SWT.MouseUp, evt -> {
                                    this.quantity++;
                                    qtyLabel.setText(String.valueOf(this.quantity));
                                    qtyLabel.getParent().layout(true);
                                });
                            });
                        });
                    });

                    // Right column: image
                    page.canvas(SWT.DOUBLE_BUFFERED | SWT.NO_BACKGROUND, imageBox -> {
                        var imgGd = gdCenter(new GridData());
                        imgGd.widthHint = 240;
                        imgGd.heightHint = 240;
                        imageBox.setLayoutData(imgGd);
                        imageBox.addPaintListener(e -> paintProductImage(e.gc, imageBox, productId));
                    });
                });

                // Actions row
                page.row(2, actionsRow -> {
                    var actionsGd = new GridData();
                    gdCenter(actionsGd);
                    gdGrabH(actionsGd);
                    gdIndent(actionsGd, 0, 20);
                    actionsRow.setLayoutData(actionsGd);
                    actionsRow.setBackground(Theme.BG_PAGE);
                    var actionsLayout = (GridLayout) actionsRow.getLayout();
                    actionsLayout.horizontalSpacing = 20;

                    page.actionButton(Theme.ICON_ARROW_LEFT, I18n.text(StoreMessages.PRODUCT_BACK), Theme.BG_PAGE, btn -> {
                        btn.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
                        btn.addListener(SWT.MouseUp, evt -> safeAction("product.onOpenProducts", () -> { if (onOpenProducts != null) onOpenProducts.run(); }));
                    });

                    page.primaryButton(Theme.ICON_BAG_PLUS, I18n.text(StoreMessages.PRODUCT_ADD_TO_CART), Theme.BG_PAGE, btn -> {
                        btn.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
                        btn.addListener(SWT.MouseUp, evt -> {
                            safeAction("product.onAddToCart", () -> { if (onAddToCart != null) onAddToCart.accept(this.quantity); });
                        });
                    });
                });

                // Error banner (hidden by default)
                this.errorBanner = page.errorBanner(12, false, eb -> {});
            });
        });
    }

    private String[] parseDescription(String desc) {
        if (desc == null || desc.isBlank()) return new String[]{I18n.text(StoreMessages.PRODUCT_NO_DESCRIPTION)};
        desc = desc.replaceAll("</?ul>|</?ol>", "");
        desc = desc.replaceAll("<br\\s*/?>", "\n");
        if (desc.contains("<li>")) {
            var parts = desc.split("<li>");
            var result = new String[parts.length];
            for (int i = 0; i < parts.length; i++) {
                result[i] = parts[i].replaceAll("<[^>]+>", "").trim();
            }
            return result;
        }
        return desc.split("\n");
    }

    // ========== SURFACES ==========

    private void paintPriceBadge(GC gc, Rectangle bounds, String priceText) {
        gc.setAntialias(SWT.ON);
        gc.setBackground(Theme.BG_ICON_BOX);
        gc.fillRoundRectangle(0, 0, bounds.width, bounds.height, 8, 8);
        gc.setFont(Theme.FONT_PRICE_LARGE);
        gc.setForeground(Theme.PRIMARY_BLUE);
        var ext = gc.textExtent(priceText);
        gc.drawText(priceText, (bounds.width - ext.x) / 2, (bounds.height - ext.y) / 2, true);
    }

    private void paintProductImage(GC gc, Canvas imageBox, long productId) {
        gc.setAntialias(SWT.ON);
        int w = imageBox.getBounds().width;
        int h = imageBox.getBounds().height;

        // Fill the full rectangle first so corners outside the rounded rect
        // don't expose native widget garbage (needed on Linux/GTK with SWT.NO_BACKGROUND).
        gc.setBackground(Theme.BG_PAGE);
        gc.fillRectangle(0, 0, w, h);

        gc.setBackground(Theme.BG_IMAGE_PLACEHOLDER);
        gc.fillRoundRectangle(0, 0, w, h, 12, 12);

        var productImage = ProductImageCache.getInstance().getImage(imageBox, productId);
        if (productImage != null && !productImage.isDisposed()) {
            var imgBounds = productImage.getBounds();
            double scale = Math.min((double) w / imgBounds.width, (double) h / imgBounds.height) * 0.85;
            int drawW = (int) (imgBounds.width * scale);
            int drawH = (int) (imgBounds.height * scale);
            int drawX = (w - drawW) / 2;
            int drawY = (h - drawH) / 2;
            gc.setInterpolation(SWT.HIGH);
            gc.drawImage(productImage, 0, 0, imgBounds.width, imgBounds.height, drawX, drawY, drawW, drawH);
        } else {
            gc.setFont(Theme.FONT_ICON_LARGE);
            gc.setForeground(Theme.FG_TEXT_SUBTLE);
            var icon = Theme.ICON_BAG_CHECK;
            var ext = gc.textExtent(icon);
            gc.drawText(icon, (w - ext.x) / 2, (h - ext.y) / 2, true);
        }
    }
}
