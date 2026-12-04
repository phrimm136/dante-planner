package org.danteplanner.backend.user.service;

import org.springframework.stereotype.Service;

import org.danteplanner.backend.user.api.AccountLocks;
import org.danteplanner.backend.user.api.HeldAccount;
import org.danteplanner.backend.user.api.OwnedAccount;
import org.danteplanner.backend.user.repository.UserRepository;

@Service
public class AccountLocksAdapter implements AccountLocks {

    private final UserRepository userRepository;

    public AccountLocksAdapter(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public HeldAccount hold(long userId) {
        return userRepository.hold(userId);
    }

    @Override
    public OwnedAccount own(long userId) {
        return userRepository.own(userId);
    }
}
