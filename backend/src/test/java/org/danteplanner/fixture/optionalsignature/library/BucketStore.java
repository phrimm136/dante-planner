package org.danteplanner.fixture.optionalsignature.library;

import java.util.Optional;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.proxy.AsyncProxyManager;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.distributed.proxy.RemoteBucketBuilder;

public class BucketStore implements ProxyManager<byte[]> {

    @Override
    public RemoteBucketBuilder<byte[]> builder() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<BucketConfiguration> getProxyConfiguration(byte[] key) {
        return Optional.empty();
    }

    public Optional<BucketConfiguration> getProxyConfiguration(String key) {
        return Optional.empty();
    }

    @Override
    public void removeProxy(byte[] key) {
    }

    @Override
    public boolean isAsyncModeSupported() {
        return false;
    }

    @Override
    public AsyncProxyManager<byte[]> asAsync() {
        throw new UnsupportedOperationException();
    }
}
