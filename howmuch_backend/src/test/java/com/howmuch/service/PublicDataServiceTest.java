package com.howmuch.service;

import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.CollectionReference;
import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.WriteResult;
import com.google.api.core.ApiFuture;
import com.howmuch.dto.StoreDto;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.concurrent.ExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublicDataServiceTest {

    @Test
    void refusesToStartWithoutAServerSideApiKey() {
        PublicDataService service = new PublicDataService(
                WebClient.builder(),
                mock(GeocodingService.class),
                mock(Firestore.class),
                "");

        assertThatThrownBy(service::syncAllPublicDataInBackground)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PUBLIC_DATA_API_KEY");
    }

    @Test
    void reportsSuccessfulFirestoreWrites() throws Exception {
        Firestore firestore = mock(Firestore.class);
        CollectionReference collection = mock(CollectionReference.class);
        DocumentReference document = mock(DocumentReference.class);
        @SuppressWarnings("unchecked")
        ApiFuture<WriteResult> future = mock(ApiFuture.class);
        String expectedId = FirebaseService.stableStoreId("Store", "Seoul Jongno", null);
        when(firestore.collection("stores")).thenReturn(collection);
        when(collection.document(expectedId)).thenReturn(document);
        when(document.set(org.mockito.ArgumentMatchers.any(StoreDto.class))).thenReturn(future);

        PublicDataService service = serviceWith(firestore);

        assertThat(service.saveToFirestore(store()).block()).isTrue();
    }

    @Test
    void keepsSameNamedStoresInTheSameDistrictDistinctByAddress() throws Exception {
        Firestore firestore = mock(Firestore.class);
        CollectionReference collection = mock(CollectionReference.class);
        DocumentReference docA = mock(DocumentReference.class);
        DocumentReference docB = mock(DocumentReference.class);
        @SuppressWarnings("unchecked")
        ApiFuture<WriteResult> future = mock(ApiFuture.class);
        String idA = FirebaseService.stableStoreId("Store", "서울 종로구 1길 1", "02-111-1111");
        String idB = FirebaseService.stableStoreId("Store", "서울 종로구 2길 2", "02-222-2222");
        assertThat(idA).isNotEqualTo(idB);
        when(firestore.collection("stores")).thenReturn(collection);
        when(collection.document(idA)).thenReturn(docA);
        when(collection.document(idB)).thenReturn(docB);
        when(docA.set(org.mockito.ArgumentMatchers.any(StoreDto.class))).thenReturn(future);
        when(docB.set(org.mockito.ArgumentMatchers.any(StoreDto.class))).thenReturn(future);

        PublicDataService service = serviceWith(firestore);

        StoreDto branchA = StoreDto.builder()
                .storeName("Store").cityProvince("서울").cityDistrict("종로구")
                .address("서울 종로구 1길 1").phoneNumber("02-111-1111").build();
        StoreDto branchB = StoreDto.builder()
                .storeName("Store").cityProvince("서울").cityDistrict("종로구")
                .address("서울 종로구 2길 2").phoneNumber("02-222-2222").build();

        assertThat(service.saveToFirestore(branchA).block()).isTrue();
        assertThat(service.saveToFirestore(branchB).block()).isTrue();
    }

    @Test
    void reportsFailedFirestoreWritesWithoutCountingThemAsSaved() throws Exception {
        Firestore firestore = mock(Firestore.class);
        CollectionReference collection = mock(CollectionReference.class);
        DocumentReference document = mock(DocumentReference.class);
        @SuppressWarnings("unchecked")
        ApiFuture<WriteResult> future = mock(ApiFuture.class);
        String expectedId = FirebaseService.stableStoreId("Store", "Seoul Jongno", null);
        when(firestore.collection("stores")).thenReturn(collection);
        when(collection.document(expectedId)).thenReturn(document);
        when(document.set(org.mockito.ArgumentMatchers.any(StoreDto.class))).thenReturn(future);
        when(future.get()).thenThrow(new ExecutionException(new RuntimeException("write failed")));

        PublicDataService service = serviceWith(firestore);

        assertThat(service.saveToFirestore(store()).block()).isFalse();
    }

    private PublicDataService serviceWith(Firestore firestore) {
        return new PublicDataService(
                WebClient.builder(),
                mock(GeocodingService.class),
                firestore,
                "test-key");
    }

    private StoreDto store() {
        return StoreDto.builder()
                .storeName("Store")
                .cityProvince("Seoul")
                .cityDistrict("Jongno")
                .build();
    }
}
