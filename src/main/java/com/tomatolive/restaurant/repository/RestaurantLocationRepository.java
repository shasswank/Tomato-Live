
package com.tomatolive.restaurant.repository;

import com.tomatolive.restaurant.entity.RestaurantLocation;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RestaurantLocationRepository
        extends JpaRepository<RestaurantLocation, Long> {
}
