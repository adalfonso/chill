package com.adalfonso.chill.media.library;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import androidx.annotation.Nullable;
import com.adalfonso.chill.media.auth.HttpTransport;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.WebViewCookieJar;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Hands album covers to the car. Android Auto only shows list pictures that have a local {@code
 * content://} address, so it asks this provider, which answers from a {@link CoverCache}. It is
 * open to other apps because Android Auto is one; all they can read is a cover, by its filename.
 */
public final class CoverProvider extends ContentProvider {

  private CoverCache covers;

  /**
   * The local address of a cover.
   *
   * @param context used for the app's id, which the address starts with
   * @param filename the cover's server filename
   * @return the address to give the car
   */
  public static Uri uriFor(Context context, String filename) {
    return new Uri.Builder()
        .scheme(ContentResolver.SCHEME_CONTENT)
        .authority(context.getPackageName() + ".covers")
        .appendPath(filename)
        .build();
  }

  /**
   * Starts the provider. Android runs this at every app start, so the real setup waits until a
   * cover is asked for.
   *
   * @return always true, for started
   */
  @Override
  public boolean onCreate() {
    return true;
  }

  /**
   * Opens a cover for reading, downloading it first if needed. Android calls this off the main
   * thread.
   *
   * @param uri an address from {@link #uriFor}
   * @param mode how to open it; only reading is allowed
   * @return the open picture
   * @throws FileNotFoundException when it is not a cover, cannot be fetched, or is to be written
   */
  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)) {
      throw new FileNotFoundException("covers are read-only");
    }

    try {
      File file = covers().get(uri.getLastPathSegment()).toFile();

      return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    } catch (IOException e) {
      throw new FileNotFoundException(e.getMessage());
    }
  }

  /**
   * The kind of file at an address.
   *
   * @param uri the address
   * @return an image type, without saying which
   */
  @Override
  public String getType(Uri uri) {
    return "image/*";
  }

  /**
   * Not supported: there is nothing to list.
   *
   * @param uri the address asked about, unused
   * @param projection the columns wanted, unused
   * @param selection which rows are wanted, unused
   * @param args values for the selection, unused
   * @param sortOrder the order wanted, unused
   * @return always null
   */
  @Nullable
  @Override
  public Cursor query(
      Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
    return null;
  }

  /**
   * Not supported: covers are read-only.
   *
   * @param uri where to add, unused
   * @param values what to add, unused
   * @return always null
   */
  @Nullable
  @Override
  public Uri insert(Uri uri, ContentValues values) {
    return null;
  }

  /**
   * Not supported: covers are read-only.
   *
   * @param uri what to change, unused
   * @param values the new values, unused
   * @param selection which rows to change, unused
   * @param args values for the selection, unused
   * @return always 0
   */
  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] args) {
    return 0;
  }

  /**
   * Not supported: covers are read-only.
   *
   * @param uri what to delete, unused
   * @param selection which rows to delete, unused
   * @param args values for the selection, unused
   * @return always 0
   */
  @Override
  public int delete(Uri uri, String selection, String[] args) {
    return 0;
  }

  /**
   * The covers, set up on first use. They live in the cache folder, which Android empties when
   * space runs low.
   *
   * @return the one cache
   */
  private synchronized CoverCache covers() {
    if (covers == null) {
      Context context = getContext();

      covers =
          new CoverCache(
              new File(context.getCacheDir(), "covers").toPath(),
              new WebViewCookieJar(),
              new HttpTransport(),
              ServerConfig.fromCapacitor(context),
              System::currentTimeMillis);
    }

    return covers;
  }
}
