package com.safekeep.backend;

import com.safekeep.backend.dto.request.AssignVaultItemsRequest;
import com.safekeep.backend.dto.request.CreateRecipientRequest;
import com.safekeep.backend.dto.response.RecipientResponse;
import com.safekeep.backend.entity.Recipient;
import com.safekeep.backend.entity.User;
import com.safekeep.backend.entity.VaultItem;
import com.safekeep.backend.enums.UserStatus;
import com.safekeep.backend.exception.ResourceNotFoundException;
import com.safekeep.backend.repository.RecipientRepository;
import com.safekeep.backend.repository.UserRepository;
import com.safekeep.backend.repository.VaultItemRepository;
import com.safekeep.backend.service.AuditLogService;
import com.safekeep.backend.service.impl.RecipientService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RecipientService — Unit Tests")
class RecipientServiceUnitTest {

    @Mock RecipientRepository   recipientRepo;
    @Mock UserRepository        userRepo;
    @Mock VaultItemRepository   vaultItemRepo;
    @Mock AuditLogService       auditLogService;

    @InjectMocks RecipientService recipientService;

    private UUID userId;
    private User testUser;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        testUser = User.builder()
            .email("owner@example.com").passwordHash("hash").fullName("Owner")
            .status(UserStatus.ACTIVE).emailVerified(true)
            .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
            .lastCheckinAt(LocalDateTime.now())
            .build();
    }

    @Test
    @DisplayName("createRecipient: saves recipient and returns response with correct fields")
    void createRecipientSavesAndReturns() {
        when(userRepo.findById(userId)).thenReturn(Optional.of(testUser));
        when(recipientRepo.save(any())).thenAnswer(inv -> {
            Recipient r = inv.getArgument(0);
            // simulate DB ID assignment
            return Recipient.builder().id(UUID.randomUUID())
                .name(r.getName()).email(r.getEmail()).user(r.getUser()).build();
        });

        CreateRecipientRequest req = new CreateRecipientRequest();
        req.setName("Alice Beneficiary");
        req.setEmail("alice@beneficiary.com");

        RecipientResponse response = recipientService.createRecipient(userId, req);

        assertThat(response.getId()).isNotNull();
        assertThat(response.getName()).isEqualTo("Alice Beneficiary");
        assertThat(response.getEmail()).isEqualTo("alice@beneficiary.com");
        verify(auditLogService).log(any(), any(), any(), any());
    }

    @Test
    @DisplayName("createRecipient: throws ResourceNotFoundException if user not found")
    void createRecipientThrowsIfUserNotFound() {
        when(userRepo.findById(userId)).thenReturn(Optional.empty());

        CreateRecipientRequest req = new CreateRecipientRequest();
        req.setName("Nobody");
        req.setEmail("nobody@example.com");

        assertThatThrownBy(() -> recipientService.createRecipient(userId, req))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("deleteRecipient: removes recipient when it belongs to the user")
    void deleteRecipientSucceeds() {
        UUID recipientId = UUID.randomUUID();
        Recipient r = Recipient.builder().id(recipientId).name("Bob").email("bob@example.com")
            .user(testUser).vaultItems(new ArrayList<>()).build();
        when(recipientRepo.findByIdAndUserId(recipientId, userId)).thenReturn(Optional.of(r));

        recipientService.deleteRecipient(userId, recipientId);
        verify(recipientRepo).delete(r);
    }

    @Test
    @DisplayName("deleteRecipient: throws ResourceNotFoundException if not owned by user")
    void deleteRecipientThrowsIfNotOwned() {
        UUID recipientId = UUID.randomUUID();
        when(recipientRepo.findByIdAndUserId(recipientId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> recipientService.deleteRecipient(userId, recipientId))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(recipientRepo, never()).delete(any());
    }

    @Test
    @DisplayName("listRecipients: returns only recipients belonging to user")
    void listRecipientsReturnCorrectRecipients() {
        Recipient r1 = Recipient.builder().id(UUID.randomUUID()).name("A").email("a@x.com")
            .user(testUser).vaultItems(new ArrayList<>()).build();
        Recipient r2 = Recipient.builder().id(UUID.randomUUID()).name("B").email("b@x.com")
            .user(testUser).vaultItems(new ArrayList<>()).build();
        when(recipientRepo.findAllByUserId(userId)).thenReturn(List.of(r1, r2));

        List<RecipientResponse> results = recipientService.listRecipients(userId);
        assertThat(results).hasSize(2);
        assertThat(results).extracting(RecipientResponse::getName).containsExactlyInAnyOrder("A", "B");
    }

    @Test
    @DisplayName("assignVaultItems: correctly associates items to recipient")
    void assignVaultItemsSucceeds() {
        UUID recipientId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        VaultItem item = VaultItem.builder().id(itemId).label("Secret").isActive(true).user(testUser)
            .recipients(new ArrayList<>()).build();
        Recipient r = Recipient.builder().id(recipientId).name("Carol").email("carol@x.com")
            .user(testUser).vaultItems(new ArrayList<>()).build();

        when(recipientRepo.findByIdAndUserId(recipientId, userId)).thenReturn(Optional.of(r));
        when(vaultItemRepo.findByIdAndUserIdAndIsActiveTrue(itemId, userId)).thenReturn(Optional.of(item));
        when(vaultItemRepo.findAllByUserIdAndIsActiveTrue(userId)).thenReturn(List.of());
        when(vaultItemRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssignVaultItemsRequest req = new AssignVaultItemsRequest();
        req.setVaultItemIds(List.of(itemId));
        recipientService.assignVaultItems(userId, recipientId, req);

        assertThat(item.getRecipients()).contains(r);
        verify(vaultItemRepo).save(item);
    }
}
