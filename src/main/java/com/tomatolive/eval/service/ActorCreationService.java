
package com.tomatolive.eval.service;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.eval.dto.CreateActorsRequest;
import com.tomatolive.eval.dto.CreateActorsResponse;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.user.entity.Role;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class ActorCreationService {

    private final AuthService authService;
    private final RiderRepository riderRepository;
    private final RiderService riderService;
    private final RestaurantLocationService restaurantLocationService;

    public ActorCreationService(
            AuthService authService,
            RiderRepository riderRepository,
            RiderService riderService,
            RestaurantLocationService restaurantLocationService
    ) {
        this.authService = authService;
        this.riderRepository = riderRepository;
        this.riderService = riderService;
        this.restaurantLocationService = restaurantLocationService;
    }

    @Transactional
    public CreateActorsResponse createActors(CreateActorsRequest request) {

        double latitude = request.near().lat();
        double longitude = request.near().lng();

        List<CreateActorsResponse.RiderActor> riders = new ArrayList<>();
        List<CreateActorsResponse.RestaurantActor> restaurants = new ArrayList<>();
        List<CreateActorsResponse.CustomerActor> customers = new ArrayList<>();

        // Create riders and initialize their locations.
        for (int i = 1; i <= request.riders(); i++) {

            String name = "Eval Rider " + i;
            AuthResponse auth = createUser(name, Role.RIDER);

            Rider rider = new Rider(
                    auth.userId(),
                    name,
                    request.riderCapacity()
            );

            Rider savedRider = riderRepository.saveAndFlush(rider);

            riderService.updateLocation(
                    savedRider.getId(),
                    latitude,
                    longitude,
                    auth.userId(),
                    false
            );

            riders.add(new CreateActorsResponse.RiderActor(
                    savedRider.getId(),
                    auth.token(),
                    savedRider.getCapacity()
            ));
        }

        // Create restaurants and initialize pickup locations.
        for (int i = 1; i <= request.restaurants(); i++) {

            String name = "Eval Restaurant " + i;
            AuthResponse auth = createUser(name, Role.RESTAURANT);

            restaurantLocationService.saveOrUpdateLocation(
                    auth.userId(),
                    latitude,
                    longitude
            );

            restaurants.add(new CreateActorsResponse.RestaurantActor(
                    auth.userId(),
                    auth.token()
            ));
        }

        // Create customers.
        for (int i = 1; i <= request.customers(); i++) {

            String name = "Eval Customer " + i;
            AuthResponse auth = createUser(name, Role.CUSTOMER);

            customers.add(new CreateActorsResponse.CustomerActor(
                    auth.userId(),
                    auth.token()
            ));
        }

        return new CreateActorsResponse(riders, restaurants, customers);
    }

    private AuthResponse createUser(String name, Role role) {

        String uniqueEmail = "eval-" + UUID.randomUUID()
                + "@tomato-live.test";

        String temporaryPassword = UUID.randomUUID() + "A1!";

        RegisterRequest registerRequest = new RegisterRequest(
                name,
                uniqueEmail,
                temporaryPassword,
                role
        );

        return authService.register(registerRequest);
    }
}
