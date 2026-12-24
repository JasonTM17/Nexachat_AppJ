package com.nexachat.contact;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.contact.service.ContactService;
public class ContactServiceEmailErrorTest {

    @Test
    public void addByEmailReportsEmailAddressNotPhoneNumber() {
        UserRepository users = mock(UserRepository.class);
        when(users.findActiveByVerifiedEmail("nobody@example.com")).thenReturn(Optional.empty());
        ContactService service = new ContactService(
                mock(ContactRepository.class), users, mock(PhoneService.class), mock(UserBlockRepository.class));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.addByEmail(UUID.randomUUID(), "nobody@example.com"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getMessage()).contains("email").doesNotContain("phone");
    }
}
