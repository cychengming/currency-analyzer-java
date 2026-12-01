package com.currencyanalyzer.storage;

import com.google.api.gax.paging.Page;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GcsObjectStorageClientTests {

    @Test
    void putsGetsListsAndDeletesObjectsThroughGcsSdk() {
        Storage storage = mock(Storage.class);
        Blob created = mock(Blob.class);
        when(created.getGeneration()).thenReturn(42L);
        when(created.getSize()).thenReturn(5L);
        when(storage.create(any(BlobInfo.class), any(byte[].class))).thenReturn(created);

        Blob existing = mock(Blob.class);
        when(existing.exists()).thenReturn(true);
        when(existing.getContent()).thenReturn("hello".getBytes(StandardCharsets.UTF_8));
        when(storage.get(BlobId.of("currency-analyze", "knowledge/note.md"))).thenReturn(existing);
        when(storage.get(BlobId.of("currency-analyze", "knowledge/missing.md"))).thenReturn(null);
        when(storage.delete(BlobId.of("currency-analyze", "knowledge/note.md"))).thenReturn(true);

        Blob dirBlob = mock(Blob.class);
        when(dirBlob.isDirectory()).thenReturn(true);
        when(dirBlob.getName()).thenReturn("knowledge/");
        Blob fileBlob = mock(Blob.class);
        when(fileBlob.isDirectory()).thenReturn(false);
        when(fileBlob.getName()).thenReturn("knowledge/note.md");
        when(fileBlob.getSize()).thenReturn(5L);
        when(fileBlob.getContentType()).thenReturn("text/markdown");
        when(fileBlob.getGeneration()).thenReturn(42L);

        @SuppressWarnings("unchecked")
        Page<Blob> page = mock(Page.class);
        when(page.iterateAll()).thenReturn(List.of(dirBlob, fileBlob));
        when(storage.list(eq("currency-analyze"), any(Storage.BlobListOption.class))).thenReturn(page);
        when(storage.list("currency-analyze")).thenReturn(page);

        GcsObjectStorageClient client = new GcsObjectStorageClient("proj-1", "currency-analyze", () -> storage);

        assertEquals("gcs", client.providerName());
        assertEquals("currency-analyze", client.bucketName());

        ObjectStorageClient.StoredObject stored = client.put("/knowledge/note.md", "hello".getBytes(StandardCharsets.UTF_8), "text/markdown");
        assertEquals("knowledge/note.md", stored.key());
        assertEquals("42", stored.generation());
        assertEquals(5L, stored.sizeBytes());

        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), client.get("knowledge/note.md").orElseThrow());
        assertTrue(client.get("knowledge/missing.md").isEmpty());
        assertTrue(client.delete("knowledge/note.md"));

        List<ObjectStorageClient.StoredObjectSummary> prefixed = client.list("/knowledge");
        assertEquals(1, prefixed.size());
        assertEquals("knowledge/note.md", prefixed.getFirst().key());
        assertEquals(1, client.list("").size());
    }

    @Test
    void wrapsGcsSdkFailuresAndValidatesInputs() {
        Storage storage = mock(Storage.class);
        com.google.cloud.storage.StorageException sdkFailure = new com.google.cloud.storage.StorageException(403, "denied");
        when(storage.create(any(BlobInfo.class), any(byte[].class))).thenThrow(sdkFailure);
        when(storage.get(any(BlobId.class))).thenThrow(sdkFailure);
        when(storage.delete(any(BlobId.class))).thenThrow(sdkFailure);
        when(storage.list(eq("currency-analyze"))).thenThrow(sdkFailure);

        GcsObjectStorageClient client = new GcsObjectStorageClient("proj-1", "currency-analyze", () -> storage);

        assertThrows(StorageException.class, () -> client.put("a.md", new byte[] {1}, "text/plain"));
        assertThrows(StorageException.class, () -> client.get("a.md"));
        assertThrows(StorageException.class, () -> client.delete("a.md"));
        assertThrows(StorageException.class, () -> client.list(""));

        assertThrows(IllegalArgumentException.class, () -> client.put(" ", new byte[] {1}, "text/plain"));
        assertThrows(IllegalArgumentException.class, () -> client.get("../secret.txt"));

        GcsObjectStorageClient noBucket = new GcsObjectStorageClient("proj-1", " ", () -> storage);
        assertThrows(StorageException.class, () -> noBucket.list(""));
    }

    @Test
    void resolvesProxyFromEnvironmentAndSelectsStorageBean() {
        Map<String, String> env = Map.of("HTTPS_PROXY", "http://127.0.0.1:7890");
        Proxy proxy = GcsObjectStorageClient.resolveProxy(env::get);
        assertNotNull(proxy);
        assertEquals(new InetSocketAddress("127.0.0.1", 7890), proxy.address());

        Proxy bareHost = GcsObjectStorageClient.resolveProxy(Map.of("HTTP_PROXY", "127.0.0.1:8080")::get);
        assertNotNull(bareHost);
        assertNull(GcsObjectStorageClient.resolveProxy(key -> null));
        assertNull(GcsObjectStorageClient.resolveProxy(Map.of("HTTPS_PROXY", "http://127.0.0.1")::get));

        StorageConfiguration config = new StorageConfiguration();
        assertInstanceOf(LocalObjectStorageClient.class, config.objectStorageClient("local", Path.of(System.getProperty("java.io.tmpdir"), "rag-cfg-test").toString(), "", "", ""));
        assertInstanceOf(GcsObjectStorageClient.class, config.objectStorageClient("gcs", "", "proj", "bucket", ""));

        StorageException ex = new StorageException("boom");
        assertEquals("boom", ex.getMessage());
    }

    @Test
    void localStorageValidatesPathsAndListsEmptyDirectory(@TempDir Path tempDir) {
        LocalObjectStorageClient local = new LocalObjectStorageClient(tempDir.resolve("missing-sub").toString());
        assertEquals("local", local.providerName());
        assertEquals("missing-sub", local.bucketName());
        assertTrue(local.list("").isEmpty());
        assertTrue(local.get("nope.md").isEmpty());
        assertFalse(local.delete("nope.md"));

        byte[] one = "one".getBytes(StandardCharsets.UTF_8);
        ObjectStorageClient.StoredObject stored = local.put("a/one.md", one, "text/markdown");
        local.put("b/two.md", "two".getBytes(StandardCharsets.UTF_8), "text/markdown");
        assertEquals(1, local.list("a").size());
        assertEquals(stored.generation(), local.list("a/").getFirst().generation());
        assertEquals(2, local.list("").size());

        assertThrows(IllegalArgumentException.class, () -> local.get("../escape.md"));
        assertThrows(IllegalArgumentException.class, () -> local.put("", new byte[] {1}, "text/plain"));
    }

    @Test
    void listPrefixStaysInsideDirectoryAndRejectsTraversal(@TempDir Path tempDir) {
        LocalObjectStorageClient local = new LocalObjectStorageClient(tempDir.toString());
        local.put("knowledge/note.md", "note".getBytes(StandardCharsets.UTF_8), "text/markdown");
        local.put("knowledge-other/secret.md", "secret".getBytes(StandardCharsets.UTF_8), "text/plain");
        local.put("knowledge.md", "root".getBytes(StandardCharsets.UTF_8), "text/markdown");

        List<ObjectStorageClient.StoredObjectSummary> scoped = local.list("knowledge");
        assertEquals(1, scoped.size());
        assertEquals("knowledge/note.md", scoped.getFirst().key());
        assertEquals(List.of("knowledge/note.md"), local.list("/knowledge/").stream().map(ObjectStorageClient.StoredObjectSummary::key).toList());
        assertEquals(List.of("knowledge/note.md"), local.list("knowledge\\").stream().map(ObjectStorageClient.StoredObjectSummary::key).toList());
        assertEquals(3, local.list("  ").size());
        assertEquals(3, local.list("///").size());

        assertThrows(IllegalArgumentException.class, () -> local.list(".."));
        assertThrows(IllegalArgumentException.class, () -> local.list("knowledge/../../etc"));
        assertThrows(IllegalArgumentException.class, () -> local.list("knowledge/\nsecret"));
    }

    @Test
    void gcsListPrefixDoesNotIncludeSiblingObjects() {
        Storage storage = mock(Storage.class);
        Blob note = blob("knowledge/note.md", 4L);
        Blob sibling = blob("knowledge-other/secret.md", 6L);
        Blob exactStem = blob("knowledge.md", 3L);
        Blob directory = mock(Blob.class);
        when(directory.isDirectory()).thenReturn(true);
        when(directory.getName()).thenReturn("knowledge/");

        @SuppressWarnings("unchecked")
        Page<Blob> page = mock(Page.class);
        when(page.iterateAll()).thenReturn(List.of(directory, note, sibling, exactStem));
        when(storage.list(eq("currency-analyze"), any(Storage.BlobListOption.class))).thenReturn(page);

        GcsObjectStorageClient client = new GcsObjectStorageClient("proj-1", "currency-analyze", () -> storage);
        List<ObjectStorageClient.StoredObjectSummary> scoped = client.list("knowledge");
        assertEquals(List.of("knowledge/note.md"), scoped.stream().map(ObjectStorageClient.StoredObjectSummary::key).toList());

        ArgumentCaptor<Storage.BlobListOption> optionCaptor = ArgumentCaptor.forClass(Storage.BlobListOption.class);
        verify(storage).list(eq("currency-analyze"), optionCaptor.capture());
        assertEquals(Storage.BlobListOption.prefix("knowledge/"), optionCaptor.getValue());

        assertEquals(List.of("knowledge/note.md"), client.list("knowledge\\").stream().map(ObjectStorageClient.StoredObjectSummary::key).toList());
        verify(storage, times(2)).list(eq("currency-analyze"), eq(Storage.BlobListOption.prefix("knowledge/")));

        assertThrows(IllegalArgumentException.class, () -> client.list("../other-bucket"));
        assertThrows(IllegalArgumentException.class, () -> client.list("knowledge/..\u0000"));
    }

    private static Blob blob(String name, long size) {
        Blob blob = mock(Blob.class);
        when(blob.isDirectory()).thenReturn(false);
        when(blob.getName()).thenReturn(name);
        when(blob.getSize()).thenReturn(size);
        when(blob.getContentType()).thenReturn("text/plain");
        when(blob.getGeneration()).thenReturn(7L);
        return blob;
    }
}
