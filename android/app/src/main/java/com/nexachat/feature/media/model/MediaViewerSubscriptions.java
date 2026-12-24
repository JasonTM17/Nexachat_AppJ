package com.nexachat.feature.media.model;

import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
/** Separates in-flight image loads from SAF export work in the media viewer. */
public final class MediaViewerSubscriptions {

    private final CompositeDisposable imageLoads = new CompositeDisposable();
    private final CompositeDisposable exports = new CompositeDisposable();

    public void addImageLoad(Disposable disposable) {
        imageLoads.add(disposable);
    }

    public void addExport(Disposable disposable) {
        exports.add(disposable);
    }

    public void clearImageLoads() {
        imageLoads.clear();
    }

    public void clearOnDestroyView() {
        imageLoads.clear();
    }

    public void clearOnDestroy() {
        exports.clear();
        imageLoads.clear();
    }
}
