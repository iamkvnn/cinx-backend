package com.cinx.auth.account.application.port;

import com.cinx.auth.account.domain.RoleCatalog;

/** Port: reads the role rules (role_composite, role_permission). They change only by migration. */
public interface RoleCatalogLoader {
    RoleCatalog load();
}
