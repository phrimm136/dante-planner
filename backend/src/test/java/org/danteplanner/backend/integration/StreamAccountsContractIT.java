package org.danteplanner.backend.integration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.test.context.SpringBootTest;

import org.junit.jupiter.api.Tag;

import org.danteplanner.backend.config.TestConfig;
import org.danteplanner.backend.shared.sse.StreamAccountProvider;
import org.danteplanner.backend.support.StreamAccountsContract;
import org.danteplanner.backend.user.entity.User;
import org.danteplanner.backend.user.repository.UserRepository;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("it")
@Tag("containerized")
@Import(TestConfig.class)
class StreamAccountsContractIT extends SharedMySqlContainerSupport implements StreamAccountsContract {

    @Autowired
    private StreamAccountProvider streamAccountProvider;

    @Autowired
    private UserRepository userRepository;

    @Override
    public StreamAccountProvider accounts() {
        return streamAccountProvider;
    }

    @Override
    public User persisted(User user) {
        return userRepository.insert(user);
    }
}
