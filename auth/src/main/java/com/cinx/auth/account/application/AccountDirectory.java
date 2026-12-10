package com.cinx.auth.account.application;

import java.util.concurrent.atomic.AtomicReference;
import com.cinx.auth.account.application.port.RoleCatalogLoader;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountRepository;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.account.domain.RoleCatalog;
import com.cinx.auth.identity.application.IdentityRestrictions;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class AccountDirectory implements IAccountDirectory, IAccountRoles {
    private final AccountRepository accounts;
    private final RoleCatalogLoader catalogLoader;
    private final IdentityRestrictions restrictions;
    private final AtomicReference<RoleCatalog> catalog = new AtomicReference<>();

    public AccountDirectory(AccountRepository accounts, RoleCatalogLoader catalogLoader, IdentityRestrictions restrictions) {
        this.accounts = accounts;
        this.catalogLoader = catalogLoader;
        this.restrictions = restrictions;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AccountView> find(String accountId) {
        return accounts.findById(accountId).map(this::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> emailOf(String accountId) {
        return accounts.findById(accountId).map(Account::getEmail);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Set<String> directRoles(String accountId) {
        return accounts.findById(accountId).map(account -> java.util.Set.copyOf(account.getRoles())).orElse(java.util.Set.of());
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Set<String> effectiveRoles(String accountId) {
        return accounts.findById(accountId).map(account -> catalog().effectiveRoles(account.getRoles()))
                .orElse(java.util.Set.of());
    }

    @Override
    @Transactional
    public void addRoles(String accountId, java.util.Set<String> roles) {
        accounts.lockById(accountId).ifPresent(account -> {
            account.getRoles().addAll(roles);
            accounts.save(account);
        });
    }

    @Override
    @Transactional
    public void removeRoles(String accountId, java.util.Set<String> roles) {
        accounts.lockById(accountId).ifPresent(account -> {
            account.getRoles().removeAll(roles);
            accounts.save(account);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> findActiveAccountIdsWithRole(String role) {
        return accounts.findIdsByRoleAndStatus(role, AccountStatus.ACTIVE);
    }

    public AccountView view(Account account) {
        RoleCatalog roles = catalog();
        AccountStatus status = account.getStatus();
        Instant banExpiresAt = null;
        var ban = status == AccountStatus.ACTIVE ? restrictions.activeBan(account.getId()) : Optional.<IdentityRestrictions.ActiveBan>empty();
        if (ban.isPresent()) {
            status = AccountStatus.BANNED;
            banExpiresAt = ban.get().expiresAt();
        }
        return new AccountView(account.getId(), account.getEmail(), account.getDisplayName(), status, banExpiresAt,
                account.hasPassword(), account.isStaff(),
                List.copyOf(roles.effectiveRoles(account.getRoles())),
                List.copyOf(roles.entitlements(account.getRoles())));
    }

    private RoleCatalog catalog() {
        RoleCatalog current = catalog.get();
        if (current == null) {
            current = catalogLoader.load();
            catalog.set(current);
        }
        return current;
    }
}
