package br.com.wdc.store.persistence.client;

import br.com.wdc.framework.commons.http.HttpTransport;
import br.com.wdc.framework.domain.codec.ModelCodec;
import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.store.domain.product.Product;
import br.com.wdc.store.domain.product.ProductCriteria;
import br.com.wdc.store.domain.product.ProductRepository;

public class HttpProductRepository extends HttpRepository<Product, ProductCriteria, Long> implements ProductRepository {

    public HttpProductRepository(HttpTransport transport, ModelCodec<Product, ProductCriteria> codec) {
        super(transport, codec, "/api/repo/product");
    }

    /** The price as the column keeps it, and the description as sanitized. */
    @Override
    protected void adoptRecorded(Product product, Product recorded) {
        product.withPrice(recorded.price())
                .withDescription(recorded.description());
    }

    @Override
    public byte[] fetchImage(Long productId) {
        return transport().getBytes(imagePath(productId));
    }

    /** {@code null} clears the image: it goes as an empty body, and an empty image is no image. */
    @Override
    public boolean updateImage(Long productId, byte[] image) {
        return transport().putBytes(imagePath(productId), image == null ? new byte[0] : image);
    }

    private String imagePath(Long productId) {
        if (productId == null) {
            throw new InvalidRequestException("image of a product without the key");
        }
        return basePath() + "/" + productId + "/image";
    }
}
