package com.hub;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface Repos {
    interface Devices extends JpaRepository<Domain.Device, Long> {
        Optional<Domain.Device> findByToken(String token);
    }
    interface Cmds extends JpaRepository<Domain.Cmd, Long> {
        List<Domain.Cmd> findTop30ByOrderByIdDesc();
        List<Domain.Cmd> findByDeviceIdAndStatusOrderById(Long deviceId, String status);
    }
    interface Events extends JpaRepository<Domain.Event, Long> {
        List<Domain.Event> findTop50ByOrderByIdDesc();
    }
    interface Users extends JpaRepository<Domain.User, Long> {
        Optional<Domain.User> findByUsername(String username);
    }
    interface Defs extends JpaRepository<Domain.CmdDef, Long> {
        Optional<Domain.CmdDef> findByDeviceIdAndName(Long deviceId, String name);
    }
}
