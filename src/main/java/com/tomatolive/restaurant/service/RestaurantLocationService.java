
package com.tomatolive.restaurant.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.repository.RestaurantLocationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RestaurantLocationService {

    private final RestaurantLocationRepository restaurantLocationRepository;

    public RestaurantLocationService(
            RestaurantLocationRepository restaurantLocationRepository) {
        this.restaurantLocationRepository = restaurantLocationRepository;
    }

    @Transactional
    public RestaurantLocation saveOrUpdateLocation(
            Long restaurantUserId,
            double latitude,
            double longitude) {

        validateCoordinates(latitude, longitude);

        RestaurantLocation location = restaurantLocationRepository
                .findById(restaurantUserId)
                .orElseGet(() -> new RestaurantLocation(
                        restaurantUserId,
                        latitude,
                        longitude
                ));

        location.updateCoordinates(latitude, longitude);

        return restaurantLocationRepository.save(location);
    }

    @Transactional(readOnly = true)
    public RestaurantLocation getLocation(Long restaurantUserId) {

        return restaurantLocationRepository.findById(restaurantUserId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Pickup location not found for restaurant: "
                                + restaurantUserId
                ));
    }

    private void validateCoordinates(double latitude, double longitude) {

        if (!Double.isFinite(latitude)
                || latitude < -90
                || latitude > 90) {
            throw new IllegalArgumentException("Invalid latitude");
        }

        if (!Double.isFinite(longitude)
                || longitude < -180
                || longitude > 180) {
            throw new IllegalArgumentException("Invalid longitude");
        }
    }
}
